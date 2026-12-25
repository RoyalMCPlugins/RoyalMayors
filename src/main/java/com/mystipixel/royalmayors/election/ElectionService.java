package com.mystipixel.royalmayors.election;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalcommon.storage.Lease;
import com.mystipixel.royalmayors.config.Candidate;
import com.mystipixel.royalmayors.config.Content;
import com.mystipixel.royalmayors.config.Perk;
import com.mystipixel.royalmayors.config.Settings;
import com.mystipixel.royalmayors.storage.ElectionRow;
import com.mystipixel.royalmayors.storage.Store;
import com.mystipixel.royalmayors.storage.TermRow;

import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The election calendar and every write to it. Runs on the database thread only.
 *
 * <p>One server holds the {@code election} lease and is the only one that opens and counts elections;
 * every server reads the same {@link Snapshot}. Casting runs on any server: it locks the election row, so a
 * ballot can never land after the count, and the address cap is checked inside the same lock.
 */
public final class ElectionService {

    /** A ballot voided by a reroll: the player may choose again. */
    public static final String VOID = "~void";
    /** A ballot voided by staff: that account cannot cast again in this election. */
    public static final String BARRED = "~barred";
    private static final String LEASE = "election";
    private static final Duration LEASE_TTL = Duration.ofSeconds(30);

    private final Store store;
    private final DbExecutor db;
    private final Lease lease;
    private final com.mystipixel.royalcommon.storage.DuplicateServerCheck duplicates;
    private final String serverId;
    private final Logger logger;
    private final Supplier<Settings> settings;
    private final Supplier<Content> content;
    private final Predicate<String> pluginPresent;
    private final Random random = new SecureRandom();
    /** When the console was last told an election could not open for want of candidates (database thread). */
    private volatile long shortWarnedAt;
    private boolean beatFailWarned;
    private static final long SHORT_WARN_EVERY = Duration.ofHours(1).toMillis();

    public ElectionService(Store store, DbExecutor db, String serverId, Logger logger, Supplier<Settings> settings,
                           Supplier<Content> content, Predicate<String> pluginPresent) throws SQLException {
        this.store = store;
        this.db = db;
        this.serverId = serverId;
        this.logger = logger;
        this.settings = settings;
        this.content = content;
        this.pluginPresent = pluginPresent;
        this.lease = new Lease(store.database().tx(), store.database().prefix(), serverId);
        this.lease.createTable();
        // warns once when another running server uses the same server id, which would split the lease
        this.duplicates = new com.mystipixel.royalcommon.storage.DuplicateServerCheck(store.database().tx(),
                store.database().prefix(), serverId, logger);
        this.duplicates.createTable();
    }

    // ---------------------------------------------------------------- tick

    /** One step of the calendar, then a fresh snapshot. Database thread. */
    public Snapshot tick() throws SQLException {
        boolean holder;
        try {
            holder = lease.tryAcquireOrRenew(LEASE, LEASE_TTL);
        } catch (SQLException e) {
            holder = false;
            logger.log(Level.WARNING, "Could not renew the election lease", e);
        }
        try {
            duplicates.beat();
            beatFailWarned = false;
        } catch (SQLException e) {
            logger.log(beatFailWarned ? Level.FINE : Level.WARNING, "Duplicate server check failed", e);
            beatFailWarned = true;
        }
        if (holder) {
            boolean paused = store.database().tx().inTransaction(tx -> "1".equals(store.state(tx, "paused")));
            if (!paused) {
                tallyDue();
                openIfDue();
            }
        }
        return snapshot();
    }

    public Snapshot snapshot() throws SQLException {
        return store.database().tx().inTransaction(tx -> {
            long now = store.now(tx);
            ElectionRow latest = store.latestElection(tx);
            List<DrawnCandidate> candidates = latest == null ? List.of() : store.candidates(tx, latest.id());
            Map<String, Integer> counts = latest == null ? Map.of() : store.counts(tx, latest.id());
            TermRow term = store.currentTerm(tx);
            boolean paused = "1".equals(store.state(tx, "paused"));
            long next = 0;
            if (latest != null && !latest.open()) {
                Instant[] window = nextWindow(latest, term, staffSkipped(tx, latest), Instant.ofEpochMilli(now),
                        settings.get());
                next = window == null ? 0 : Math.max(now, window[0].toEpochMilli());
            }
            boolean cutoff = latest != null && store.termStartedBefore(tx, latest.opensAt());
            ElectionRow closed = latest != null && !latest.open() ? latest : store.lastClosed(tx);
            return new Snapshot(latest, candidates, counts, term, paused, now, System.currentTimeMillis(), next,
                    cutoff, closed);
        });
    }

    private void tallyDue() throws SQLException {
        long now = store.database().tx().inTransaction(store::now);
        List<ElectionRow> due = store.database().tx().inTransaction(tx -> store.untalliedDue(tx, now));
        for (ElectionRow row : due) {
            tally(row.id());
        }
    }

    /** Counts one closed election. Safe to call twice: the second call finds it already counted. */
    void tally(long electionId) throws SQLException {
        Settings s = settings.get();
        Content c = content.get();
        String summary = store.database().tx().inTransaction(tx -> {
            store.lockElection(tx, electionId);
            ElectionRow row = store.election(tx, electionId);
            long now = store.now(tx);
            if (row == null || !row.open() || row.closesAt() > now) {
                return null;
            }
            List<DrawnCandidate> candidates = store.candidates(tx, electionId);
            Map<String, Integer> counts = store.counts(tx, electionId);
            // with nobody in office yet, any ballot at all is enough: an empty office helps no one
            int minimum = store.currentTerm(tx) == null ? 1 : s.minBallots;
            Tally.Result result = Tally.count(candidates, counts, minimum, s.lowTurnoutRandom,
                    new Random(row.seed()));
            if (result.outcome() == Tally.Outcome.LOW_TURNOUT_EXTEND) {
                store.finishElection(tx, electionId, ElectionRow.EXTENDED, null, null, result.totalBallots());
                store.purgeBallots(tx, electionId, s.keepBallots);
                store.audit(tx, now, "server", "tally", "election " + row.number() + ": " + result.totalBallots()
                        + " ballots, under the minimum; the sitting term carries on");
                return "extended";
            }
            DrawnCandidate mayor = result.mayor();
            DrawnCandidate minister = result.minister();
            String source = result.outcome() == Tally.Outcome.ELECTED ? "election" : "random";
            store.insertTerm(tx, electionId, mayor.candidateId(), minister == null ? null : minister.candidateId(),
                    mayor.perks(), minister == null ? null : minister.ministerPerk(), row.closesAt(), source);
            store.finishElection(tx, electionId, ElectionRow.TALLIED, mayor.candidateId(),
                    minister == null ? null : minister.candidateId(), result.totalBallots());
            store.saveResults(tx, electionId, candidates, counts);
            Candidate winner = c.candidate(mayor.candidateId());
            if (winner != null && !winner.special()) {
                store.saveStates(tx, List.of(BallotDraw.reset(winner, c.perks(), pluginPresent, random)));
            }
            store.purgeBallots(tx, electionId, s.keepBallots);
            store.audit(tx, now, "server", "tally", "election " + row.number() + ": " + mayor.candidateId()
                    + (minister == null ? "" : ", minister " + minister.candidateId()) + ", " + result.totalBallots()
                    + " ballots" + (source.equals("random") ? " (low turnout, drawn at random)" : ""));
            return mayor.candidateId();
        });
        if (summary != null) {
            logger.info("Election counted: " + summary);
        }
    }

    private void openIfDue() throws SQLException {
        Settings s = settings.get();
        store.database().tx().inTransaction(tx -> {
            store.lockCalendar(tx);
            long now = store.now(tx);
            ElectionRow latest = store.latestElection(tx);
            if (latest != null && latest.open()) {
                return null;
            }
            TermRow term = store.currentTerm(tx);
            Instant nowI = Instant.ofEpochMilli(now);
            Instant[] window = nextWindow(latest, term, staffSkipped(tx, latest), nowI, s);
            if (window == null) {
                return null;
            }
            Instant open = window[0];
            Instant close = window[1];
            if (nowI.isBefore(open)) {
                return null;
            }
            createElection(tx, now, open.toEpochMilli(), close.toEpochMilli(), term, "server");
            return null;
        });
    }

    /**
     * When the next election (one with no row yet) opens and closes, as {open, close}; null when none is due
     * because the first term is appointed by staff. {@code staffSkipped} is whether staff cancelled {@code latest}.
     */
    static Instant[] nextWindow(ElectionRow latest, TermRow term, boolean staffSkipped, Instant now, Settings s) {
        Calendar cal = s.calendar;
        if (latest == null) {
            if (term == null && !s.firstTermByElection) {
                return null;
            }
            Instant close = cal.firstClose(now);
            return new Instant[]{term == null ? now : cal.openFor(close), close};
        }
        if (term == null && staffSkipped && ElectionRow.SKIPPED.equals(latest.status())) {
            // staff cancelled it: wait for the next slot on the calendar after the one it would have used, rather
            // than open again at once. If most of that slot has already gone, open now like a first election.
            Instant close = cal.slotOpeningAfter(Instant.ofEpochMilli(latest.closesAt()));
            Instant open = cal.openFor(close);
            if (!open.isBefore(now) || Duration.between(now, close).compareTo(Duration.between(open, close).dividedBy(2)) >= 0) {
                return new Instant[]{open, close};
            }
        }
        if (term == null) {
            // nobody holds office yet (the first election was short of ballots): open again straight away, timed
            // like the very first election
            return new Instant[]{now, cal.firstClose(now)};
        }
        Instant close = cal.upcomingClose(Instant.ofEpochMilli(latest.closesAt()), now);
        Instant open = cal.openFor(close);
        // the server was down for most of this window: a few minutes of voting should not decide a whole term,
        // so the sitting term runs on to the next one
        if (open.isBefore(now) && Duration.between(now, close).compareTo(Duration.between(open, close).dividedBy(2)) < 0) {
            close = cal.upcomingClose(close, now);
            open = cal.openFor(close);
        }
        return new Instant[]{open, close};
    }

    private boolean staffSkipped(com.mystipixel.royalcommon.storage.Tx tx, ElectionRow latest) throws SQLException {
        return latest != null && Long.toString(latest.id()).equals(store.state(tx, "staff-skipped"));
    }

    /** Opens an election, or returns false and stores nothing when too few candidates can run. */
    private boolean createElection(com.mystipixel.royalcommon.storage.Tx tx, long now, long opensAt, long closesAt,
                                   TermRow term, String actor) throws SQLException {
        Settings s = settings.get();
        Content c = content.get();
        int number = store.electionCount(tx) + 1;
        Set<String> inOffice = new HashSet<>();
        if (term != null) {
            inOffice.add(term.mayor());
            if (term.minister() != null) {
                inOffice.add(term.minister());
            }
        }
        int rotation = parseInt(store.state(tx, "special-rotation"), 0);
        long seed = random.nextLong();
        BallotDraw.Result draw = BallotDraw.draw(c.candidates(), c.perks(), pluginPresent, store.states(tx),
                inOffice, number, rotation, s.draw, new Random(seed));
        if (!draw.enough()) {
            // nothing is stored, so the calendar tries again on later ticks without filling the database
            if (!"server".equals(actor) || now - shortWarnedAt >= SHORT_WARN_EVERY) {
                shortWarnedAt = now;
                logger.warning("Election " + number + " cannot open: fewer than " + s.draw.minCandidates()
                        + " candidates are available. Add candidates or lower ballot.min-candidates."
                        + (term == null ? "" : " The sitting term carries on."));
            }
            return false;
        }
        long id = store.insertElection(tx, number, opensAt, closesAt, ElectionRow.OPEN, seed, now);
        store.insertCandidates(tx, id, draw.candidates());
        store.saveStates(tx, draw.states().values());
        store.setState(tx, "special-rotation-open", Integer.toString(rotation));
        store.setState(tx, "special-rotation", Integer.toString(draw.rotationIndex()));
        List<String> names = new ArrayList<>();
        for (DrawnCandidate d : draw.candidates()) {
            names.add(d.candidateId());
        }
        store.audit(tx, now, actor, "open", "election " + number + ": " + String.join(", ", names));
        shortWarnedAt = 0;
        return true;
    }

    // ---------------------------------------------------------------- ballots

    /** Everything about the voter that only the main thread can read, gathered before the cast. */
    public record Voter(UUID player, String addressHash, boolean enforceAddress, java.util.Set<UUID> linked) {
        public Voter(UUID player, String addressHash, boolean enforceAddress) {
            this(player, addressHash, enforceAddress, java.util.Set.of());
        }

        public Voter(UUID player, String addressHash) {
            this(player, addressHash, addressHash != null);
        }
    }

    public CompletableFuture<CastResult> cast(long electionId, Voter voter, String candidateId) {
        Settings s = settings.get();
        return db.submit("cast", () -> store.database().tx().inTransaction(tx -> {
            store.lockElection(tx, electionId);
            ElectionRow row = store.election(tx, electionId);
            long now = store.now(tx);
            // paused first: past the old close time an election that is paused is still not closed
            if (row != null && row.open() && "1".equals(store.state(tx, "paused"))) {
                return CastResult.PAUSED;
            }
            if (row == null || !row.open() || now < row.opensAt() || now >= row.closesAt()) {
                return CastResult.CLOSED;
            }
            boolean known = false;
            for (DrawnCandidate d : store.candidates(tx, electionId)) {
                known |= d.candidateId().equals(candidateId);
            }
            if (!known) {
                return CastResult.NOT_CANDIDATE;
            }
            Long firstSeen = store.firstSeen(tx, voter.player());
            if (!s.minAccountAge.isZero()
                    && (firstSeen == null || firstSeen + s.minAccountAge.toMillis() > now)) {
                return CastResult.TOO_NEW;
            }
            // While the server waits for its first mayor nobody can have joined before the election opened, so the
            // rule would bar everyone; account age and playtime still apply.
            if (s.seenBeforeOpen && (firstSeen == null || firstSeen >= row.opensAt())
                    && store.termStartedBefore(tx, row.opensAt())) {
                return CastResult.LATE;
            }
            String existing = store.ballotOf(tx, electionId, voter.player());
            if (BARRED.equals(existing)) {
                return CastResult.VOIDED;
            }
            if (candidateId.equals(existing)) {
                return CastResult.SAME;
            }
            if (existing != null && !VOID.equals(existing) && !s.allowChange) {
                return CastResult.LOCKED;
            }
            if (voter.enforceAddress() && voter.addressHash() != null
                    && store.othersOnHash(tx, electionId, voter.addressHash(), voter.player()) >= s.maxPerAddress) {
                return CastResult.ADDRESS_LIMIT;
            }
            // somebody whose ballot counts already may still change it
            if (s.ballotsPerPerson > 0 && (existing == null || VOID.equals(existing))
                    && store.ballotsOf(tx, electionId, voter.linked()) >= s.ballotsPerPerson) {
                return CastResult.PERSON_LIMIT;
            }
            if (existing == null) {
                store.insertBallot(tx, electionId, voter.player(), candidateId, now, voter.addressHash(), serverId);
                return CastResult.NEW;
            }
            store.updateBallot(tx, electionId, voter.player(), candidateId, now, voter.addressHash(), serverId);
            return CastResult.CHANGED;
        })).exceptionally(error -> {
            logger.log(Level.WARNING, "Could not record a ballot", error);
            return CastResult.ERROR;
        });
    }

    public CompletableFuture<String> ballotOf(long electionId, UUID player) {
        return db.submit("ballot", () -> store.database().tx().inTransaction(tx -> {
            String id = store.ballotOf(tx, electionId, player);
            return id == null || id.startsWith("~") ? null : id;
        }));
    }

    /** The stored choice as it is, including the void markers ({@link #VOID}, {@link #BARRED}); null for none. */
    public CompletableFuture<String> ballotRaw(long electionId, UUID player) {
        return db.submit("ballot", () -> store.database().tx().inTransaction(tx -> store.ballotOf(tx, electionId, player)));
    }

    /** True the first time this player is shown this election's result; false after, or on a database error. */
    public CompletableFuture<Boolean> claimResult(UUID player, long electionId) {
        return db.submit("result-seen", () -> store.database().tx().inTransaction(
                tx -> store.claimResult(tx, player, electionId))).exceptionally(error -> {
            logger.log(Level.WARNING, "Could not record that a player saw the election result", error);
            return false;
        });
    }

    public CompletableFuture<Void> seen(UUID player, long firstPlayed) {
        return db.<Void>submit("seen", () -> store.database().tx().inTransaction(tx -> {
            long now = store.now(tx);
            long first = firstPlayed > 0 ? Math.min(firstPlayed, now) : now;
            store.seen(tx, player, first);
            return null;
        })).exceptionally(error -> {
            logger.log(Level.WARNING, "Could not record when a player was first seen", error);
            return null;
        });
    }

    // ---------------------------------------------------------------- admin

    /**
     * Pauses or resumes the calendar. Time spent paused does not count: on resume the open election closes
     * that much later, so voters keep the time they had left.
     */
    public CompletableFuture<String> pause(String actor, boolean paused) {
        return db.submit("pause", () -> store.database().tx().inTransaction(tx -> {
            store.lockCalendar(tx);
            long now = store.now(tx);
            boolean was = "1".equals(store.state(tx, "paused"));
            if (paused == was) {
                return paused ? "already-paused" : "not-paused";
            }
            String detail = null;
            if (paused) {
                store.setState(tx, "paused", "1");
                store.setState(tx, "paused-at", Long.toString(now));
            } else {
                long since = parseLong(store.state(tx, "paused-at"), now);
                store.setState(tx, "paused", null);
                store.setState(tx, "paused-at", null);
                Long openId = store.lockLatestElection(tx);
                ElectionRow open = openId == null ? null : store.election(tx, openId);
                if (open != null && open.open() && open.closesAt() > since && now > since) {
                    long closes = open.closesAt() + (now - since);
                    store.setCloses(tx, open.id(), closes);
                    detail = "election " + open.number() + " closes " + Duration.ofMillis(now - since).toMinutes()
                            + " min later";
                }
            }
            store.audit(tx, now, actor, paused ? "pause" : "resume", detail);
            return paused ? "paused" : "resumed";
        }));
    }

    private static long parseLong(String value, long fallback) {
        try {
            return value == null ? fallback : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private boolean paused(com.mystipixel.royalcommon.storage.Tx tx) throws SQLException {
        return "1".equals(store.state(tx, "paused"));
    }

    /** Closes the open election now; the next tick counts it. */
    public CompletableFuture<String> forceEnd(String actor) {
        return db.submit("force-end", () -> store.database().tx().inTransaction(tx -> {
            ElectionRow latest = lockOpen(tx);
            if (latest == null) {
                return "no-election";
            }
            if (paused(tx)) {
                return "paused";
            }
            long now = store.now(tx);
            store.setCloses(tx, latest.id(), Math.max(latest.opensAt(), now));
            store.audit(tx, now, actor, "force-end", "election " + latest.number());
            return "ok";
        }));
    }

    /** Opens the next election right now, closing after {@code length} (or the configured length). */
    public CompletableFuture<String> startNow(String actor, Duration length) {
        return db.submit("start", () -> store.database().tx().inTransaction(tx -> {
            store.lockCalendar(tx);
            ElectionRow latest = store.latestElection(tx);
            if (latest != null && latest.open()) {
                return "already-open";
            }
            if (paused(tx)) {
                return "paused";
            }
            long now = store.now(tx);
            Duration voting = length != null ? length : settings.get().calendar.electionLength();
            return createElection(tx, now, now, now + voting.toMillis(), store.currentTerm(tx), actor)
                    ? "ok" : "not-enough";
        }));
    }

    /** Ends the open election without a result; the sitting term carries on. */
    public CompletableFuture<String> skip(String actor) {
        return db.submit("skip", () -> store.database().tx().inTransaction(tx -> {
            ElectionRow latest = lockOpen(tx);
            if (latest == null) {
                return "no-election";
            }
            long now = store.now(tx);
            store.finishElection(tx, latest.id(), ElectionRow.SKIPPED, null, null, 0);
            store.setState(tx, "staff-skipped", Long.toString(latest.id()));
            store.purgeBallots(tx, latest.id(), settings.get().keepBallots);
            store.audit(tx, now, actor, "skip", "election " + latest.number());
            return store.currentTerm(tx) == null ? "ok-no-mayor" : "ok";
        }));
    }

    /** Draws new candidates for the open election. Ballots already cast are voided, and players are told. */
    public CompletableFuture<String> reroll(String actor) {
        return db.submit("reroll", () -> store.database().tx().inTransaction(tx -> {
            ElectionRow latest = lockOpen(tx);
            if (latest == null) {
                return "no-election";
            }
            Settings s = settings.get();
            Content c = content.get();
            TermRow term = store.currentTerm(tx);
            Set<String> inOffice = new HashSet<>();
            if (term != null) {
                inOffice.add(term.mayor());
                if (term.minister() != null) {
                    inOffice.add(term.minister());
                }
            }
            // draw again from where this election's draw started; perk growth was already rolled when it opened
            int rotation = parseInt(store.state(tx, "special-rotation-open"),
                    parseInt(store.state(tx, "special-rotation"), 0));
            BallotDraw.Result draw = BallotDraw.draw(c.candidates(), c.perks(), pluginPresent, store.states(tx),
                    inOffice, latest.number(), rotation, s.draw, random, false);
            if (!draw.enough()) {
                return "not-enough";
            }
            store.saveStates(tx, draw.states().values());
            store.setState(tx, "special-rotation", Integer.toString(draw.rotationIndex()));
            store.deleteCandidates(tx, latest.id());
            store.insertCandidates(tx, latest.id(), draw.candidates());
            int voided = voidAll(tx, latest.id());
            long now = store.now(tx);
            store.audit(tx, now, actor, "reroll", "election " + latest.number() + ", " + voided + " ballots voided");
            return Integer.toString(voided);
        }));
    }

    /**
     * Locks the latest election and returns it when it is still open, else null. The lock is the first read
     * of the transaction, so every plain read after it sees the state the lock protects (on MySQL the
     * snapshot starts at the first plain read).
     */
    private ElectionRow lockOpen(com.mystipixel.royalcommon.storage.Tx tx) throws SQLException {
        Long id = store.lockLatestElection(tx);
        if (id == null) {
            return null;
        }
        ElectionRow row = store.election(tx, id);
        return row != null && row.open() ? row : null;
    }

    private int voidAll(com.mystipixel.royalcommon.storage.Tx tx, long electionId) throws SQLException {
        try (var ps = tx.connection().prepareStatement("UPDATE " + store.database().t("ballots")
                + " SET candidate_id = ? WHERE election_id = ? AND candidate_id NOT LIKE '~%'")) {
            ps.setString(1, VOID);
            ps.setLong(2, electionId);
            return ps.executeUpdate();
        }
    }

    /** Voids one player's ballot in the open election; that account cannot cast again in it. */
    public CompletableFuture<String> voidBallot(String actor, UUID player) {
        return db.submit("void", () -> store.database().tx().inTransaction(tx -> {
            ElectionRow latest = lockOpen(tx);
            if (latest == null) {
                return "no-election";
            }
            String existing = store.ballotOf(tx, latest.id(), player);
            if (existing == null || BARRED.equals(existing)) {
                return "no-ballot";
            }
            long now = store.now(tx);
            store.voidBallot(tx, latest.id(), player);
            store.audit(tx, now, actor, "void", player.toString());
            return "ok";
        }));
    }

    /** Puts a mayor in office now, outside the election. The next counted election replaces them. */
    public CompletableFuture<String> setMayor(String actor, String mayorId, String ministerId) {
        Content c = content.get();
        Candidate mayor = c.candidate(mayorId);
        Candidate minister = ministerId == null ? null : c.candidate(ministerId);
        if (mayor == null || (ministerId != null && (minister == null || minister.special() || mayor.special()))) {
            return CompletableFuture.completedFuture("unknown");
        }
        if (mayor.id().equals(ministerId)) {
            return CompletableFuture.completedFuture("same");
        }
        return db.submit("set-mayor", () -> store.database().tx().inTransaction(tx -> {
            Map<String, CandidateState> states = store.states(tx);
            List<String> perks;
            if (mayor.allPerks() || mayor.special()) {
                perks = BallotDraw.validPerks(mayor.perks(), c.perks(), pluginPresent);
            } else if (states.containsKey(mayor.id())
                    && !BallotDraw.usableHeld(states.get(mayor.id()), mayor, c.perks(), pluginPresent).isEmpty()) {
                perks = BallotDraw.usableHeld(states.get(mayor.id()), mayor, c.perks(), pluginPresent);
            } else {
                perks = BallotDraw.reset(mayor, c.perks(), pluginPresent, random).heldPerks();
            }
            String ministerPerk = null;
            if (minister != null) {
                List<String> pool = new ArrayList<>();
                for (String id : BallotDraw.validPerks(minister.perks(), c.perks(), pluginPresent)) {
                    Perk perk = c.perk(id);
                    if (perk.minister()) {
                        pool.add(id);
                    }
                }
                ministerPerk = pool.isEmpty() ? null : pool.get(random.nextInt(pool.size()));
            }
            long now = store.now(tx);
            store.insertTerm(tx, null, mayor.id(), ministerPerk == null ? null : minister.id(), perks, ministerPerk,
                    now, "admin");
            store.audit(tx, now, actor, "set-mayor", mayor.id() + (minister == null ? "" : ", minister " + minister.id()));
            return "ok";
        }));
    }

    public CompletableFuture<List<String>> auditLines(int limit) {
        return db.submit("audit", () -> store.database().tx().inTransaction(tx -> store.recentAudit(tx, limit)));
    }

    public CompletableFuture<List<String[]>> addressGroups(long electionId) {
        return db.submit("audit", () -> store.database().tx().inTransaction(tx -> store.ipGroups(tx, electionId, 20)));
    }

    public CompletableFuture<List<String[]>> ballotsOnAddress(long electionId, String hashPrefix) {
        return db.submit("audit", () -> store.database().tx().inTransaction(
                tx -> store.ballotsOnHash(tx, electionId, hashPrefix)));
    }

    /** A past term with the final ballots of the election that started it (empty when not saved). */
    public record HistoryEntry(TermRow term, Map<String, Integer> results) {
    }

    public CompletableFuture<List<HistoryEntry>> history(int limit) {
        return db.submit("history", () -> store.database().tx().inTransaction(tx -> {
            List<TermRow> terms = store.history(tx, limit);
            List<Long> ids = new ArrayList<>();
            for (TermRow t : terms) {
                if (t.electionId() != null) {
                    ids.add(t.electionId());
                }
            }
            Map<Long, java.util.LinkedHashMap<String, Integer>> results = store.results(tx, ids);
            List<HistoryEntry> out = new ArrayList<>();
            for (TermRow t : terms) {
                Map<String, Integer> r = t.electionId() == null ? null : results.get(t.electionId());
                out.add(new HistoryEntry(t, r == null ? Map.of() : r));
            }
            return out;
        }));
    }

    /** True the first time this player's ballot in this election is rewarded; false after, or on an error. */
    public CompletableFuture<Boolean> claimBallotReward(long electionId, UUID player) {
        return db.submit("ballot-reward", () -> store.database().tx().inTransaction(
                tx -> store.claimBallotReward(tx, electionId, player, store.now(tx)))).exceptionally(error -> {
            logger.log(Level.WARNING, "Could not record a ballot reward; it is not paid", error);
            return false;
        });
    }

    public void releaseLease() {
        try {
            lease.release(LEASE);
        } catch (SQLException e) {
            logger.log(Level.FINE, "Could not release the election lease", e);
        }
    }

    private static int parseInt(String text, int fallback) {
        try {
            return text == null ? fallback : Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
