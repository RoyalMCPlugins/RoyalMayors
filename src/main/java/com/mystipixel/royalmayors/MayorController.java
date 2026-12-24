package com.mystipixel.royalmayors;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalmayors.api.event.BallotCastEvent;
import com.mystipixel.royalmayors.api.event.ElectionCloseEvent;
import com.mystipixel.royalmayors.api.event.ElectionOpenEvent;
import com.mystipixel.royalmayors.api.event.MayorChangeEvent;
import com.mystipixel.royalmayors.config.Candidate;
import com.mystipixel.royalmayors.config.Content;
import com.mystipixel.royalmayors.config.Perk;
import com.mystipixel.royalmayors.config.Settings;
import com.mystipixel.royalmayors.election.CastResult;
import com.mystipixel.royalmayors.election.DrawnCandidate;
import com.mystipixel.royalmayors.election.ElectionService;
import com.mystipixel.royalmayors.election.Office;
import com.mystipixel.royalmayors.election.Reminders;
import com.mystipixel.royalmayors.election.Snapshot;
import com.mystipixel.royalmayors.integrity.AddressCheck;
import com.mystipixel.royalmayors.integrity.Eligibility;
import com.mystipixel.royalmayors.modifier.ModifierRegistry;
import com.mystipixel.royalmayors.perk.Elements;
import com.mystipixel.royalmayors.perk.PerkLayer;
import com.mystipixel.royalmayors.storage.ElectionRow;
import com.mystipixel.royalmayors.storage.TermRow;
import com.mystipixel.royalmayors.util.Durations;
import com.mystipixel.royalmayors.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Main-thread side of the plugin. Pulls a {@link Snapshot} every few seconds, swaps perks when the term
 * changes, announces openings, reminders and results, and runs the ballot flow from the menus.
 */
public final class MayorController implements Listener {

    private static final long CLICK_GUARD_MS = 750;

    private final RoyalMayorsPlugin plugin;
    private final ElectionService service;
    private final DbExecutor db;
    private final Eligibility eligibility;
    private final AddressCheck addressCheck;

    private volatile Snapshot snapshot = Snapshot.EMPTY;
    private boolean firstApply = true;
    private long lastTermId = Long.MIN_VALUE;
    private boolean inFlight;
    private BukkitTask task;
    private final Set<String> remindersSent = new HashSet<>();
    private final Map<UUID, String> myBallots = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastClick = new ConcurrentHashMap<>();
    private final Set<UUID> casting = ConcurrentHashMap.newKeySet();

    public MayorController(RoyalMayorsPlugin plugin, ElectionService service, DbExecutor db, Eligibility eligibility,
                           AddressCheck addressCheck) {
        this.plugin = plugin;
        this.service = service;
        this.db = db;
        this.eligibility = eligibility;
        this.addressCheck = addressCheck;
    }

    private Settings settings() {
        return plugin.settings();
    }

    private Content content() {
        return plugin.content();
    }

    private Messages lang() {
        return plugin.messages();
    }

    public Snapshot snapshot() {
        return snapshot;
    }

    public ElectionService service() {
        return service;
    }

    // ---------------------------------------------------------------- polling

    public void start() {
        stop();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::poll, 20L, 100L);
        for (Player player : Bukkit.getOnlinePlayers()) {
            joined(player, false);
        }
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        inFlight = false;
    }

    /** Asks for a fresh snapshot now (after a ballot or an admin change). */
    public void pollSoon() {
        Bukkit.getScheduler().runTaskLater(plugin, this::poll, 2L);
    }

    private void poll() {
        addressCheck.survey(settings());
        if (inFlight) {
            return;
        }
        inFlight = true;
        db.submit("tick", service::tick).whenComplete((next, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
            inFlight = false;
            if (error != null) {
                plugin.getLogger().log(Level.WARNING, "Election update failed; trying again shortly", error);
                return;
            }
            apply(next);
        }));
    }

    void apply(Snapshot next) {
        Snapshot prev = snapshot;
        snapshot = next;
        Office.setElectionOpen(next.electionOpen());

        TermRow term = next.term();
        long termId = term == null ? -1 : term.id();
        Runnable announceMayor = null;
        if (termId != lastTermId) {
            lastTermId = termId;
            Office office = term == null ? Office.EMPTY
                    : new Office(term.mayor(), term.minister(), term.perks(), term.ministerPerk(), term.source());
            Office.set(office);
            PerkLayer.rebuild(content());
            if (!firstApply) {
                Bukkit.getPluginManager().callEvent(new MayorChangeEvent(office.mayor(), office.minister(),
                        new ArrayList<>(office.allPerks()), office.source()));
                if (term != null) {
                    // sent after the election result below, so the lines read in order
                    announceMayor = () -> broadcast("announce-new-mayor", "mayor", name(term.mayor()), "minister",
                            term.minister() == null ? lang().raw("none") : name(term.minister()));
                }
            }
        }

        ElectionRow election = next.election();
        ElectionRow before = prev.election();
        if (!firstApply && election != null) {
            boolean newlyOpen = election.open() && (before == null || before.id() != election.id() || !before.open());
            if (newlyOpen) {
                List<String> ids = new ArrayList<>();
                for (DrawnCandidate c : next.candidates()) {
                    ids.add(c.candidateId());
                }
                Bukkit.getPluginManager().callEvent(new ElectionOpenEvent(election.number(), ids, election.closesAt()));
                myBallots.clear();
                if (settings().announceOpen) {
                    broadcast("announce-open", "number", Integer.toString(election.number()),
                            "time", Durations.format(Duration.ofMillis(election.closesAt() - next.now())));
                }
            }
            boolean justClosed = before != null && before.id() == election.id() && before.open() && !election.open();
            if (justClosed) {
                Bukkit.getPluginManager().callEvent(new ElectionCloseEvent(election.number(), election.winner(),
                        election.minister(), election.total()));
                if (settings().announceClose) {
                    if (election.winner() != null) {
                        broadcast("announce-result", "number", Integer.toString(election.number()),
                                "mayor", name(election.winner()), "ballots", Integer.toString(election.total()));
                    } else if (ElectionRow.EXTENDED.equals(election.status())) {
                        broadcast(next.term() == null ? "announce-extended-no-mayor" : "announce-extended",
                                "number", Integer.toString(election.number()));
                    } else {
                        broadcast(next.term() == null ? "announce-skipped-no-mayor" : "announce-skipped",
                                "number", Integer.toString(election.number()));
                    }
                }
            }
        }

        if (announceMayor != null) {
            announceMayor.run();
        }

        // reminders before the close, each once per election; one line even when several are due at once,
        // and none that is as long as the election itself (the opening announcement already says it)
        if (next.electionOpen()) {
            long left = election.closesAt() - next.now();
            long length = election.closesAt() - election.opensAt();
            boolean due = Reminders.due(settings().reminders, election.id(), left, length, remindersSent);
            if (due && !firstApply) {
                broadcast("announce-reminder", "time", Durations.format(Duration.ofMillis(left)));
            }
        }
        firstApply = false;
    }

    private void broadcast(String key, String... pairs) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            lang().send(player, key, pairs);
        }
        Bukkit.getConsoleSender().sendMessage(lang().format(null, key, pairs));
    }

    // ---------------------------------------------------------------- players

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        joined(event.getPlayer(), true);
    }

    // the account-age and seen-before-open rules the cast itself checks, judged from the player's first join
    private boolean oldEnough(Player player, Snapshot snap) {
        long first = player.getFirstPlayed();
        if (first <= 0 || snap.election() == null) {
            return false;
        }
        Settings s = settings();
        if (!s.minAccountAge.isZero() && first + s.minAccountAge.toMillis() > snap.now()) {
            return false;
        }
        return !s.seenBeforeOpen || !snap.joinCutoff() || first < snap.election().opensAt();
    }

    private void joined(Player player, boolean remind) {
        UUID id = player.getUniqueId();
        service.seen(id, player.getFirstPlayed());
        Snapshot snap = snapshot;
        if (snap.election() == null || !snap.election().open()) {
            return;
        }
        long electionId = snap.election().id();
        service.ballotOf(electionId, id).thenAccept(choice -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (choice != null) {
                myBallots.put(id, choice);
            } else {
                myBallots.remove(id);
                if (remind && settings().joinReminder && player.isOnline() && snapshot.electionOpen()
                        && player.hasPermission("royalmayors.ballot")
                        && eligibility.check(player, settings()) == null
                        && oldEnough(player, snapshot)) {
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        if (player.isOnline()) {
                            lang().send(player, "join-reminder");
                        }
                    }, 60L);
                }
            }
        }));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        myBallots.remove(id);
        lastClick.remove(id);
        ModifierRegistry.forget(id);
    }

    /** The candidate this player chose in the open election, as far as this server knows. */
    public String myBallot(UUID player) {
        return myBallots.get(player);
    }

    /** Loads a player's choice before a menu draws it. */
    public void loadBallot(Player player, Runnable then) {
        Snapshot snap = snapshot;
        if (snap.election() == null || !snap.election().open()) {
            then.run();
            return;
        }
        service.ballotOf(snap.election().id(), player.getUniqueId())
                .whenComplete((choice, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (choice != null) {
                        myBallots.put(player.getUniqueId(), choice);
                    } else {
                        myBallots.remove(player.getUniqueId());
                    }
                    then.run();
                }));
    }

    // ---------------------------------------------------------------- ballots

    /** Runs a ballot from a menu click. {@code done} runs on the main thread afterwards (to redraw). */
    public void cast(Player player, String candidateId, Consumer<CastResult> done) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long previous = lastClick.put(id, now);
        if ((previous != null && now - previous < CLICK_GUARD_MS) || !casting.add(id)) {
            return;
        }
        Snapshot snap = snapshot;
        if (!snap.electionOpen() || snap.paused()) {
            casting.remove(id);
            lang().send(player, snap.paused() && snap.electionOpen() ? "election-paused" : "election-closed");
            done.accept(CastResult.CLOSED);
            return;
        }
        if (!player.hasPermission("royalmayors.ballot")) {
            casting.remove(id);
            lang().send(player, "no-permission");
            done.accept(CastResult.CLOSED);
            return;
        }
        Eligibility.Refusal refusal = eligibility.check(player, settings());
        if (refusal != null) {
            casting.remove(id);
            lang().send(player, refusal.langKey(), "detail", refusal.detail());
            done.accept(CastResult.TOO_NEW);
            return;
        }
        String before = myBallots.get(id);
        if (candidateId.equals(before)) {
            casting.remove(id);
            lang().send(player, "ballot-same", "candidate", name(candidateId));
            done.accept(CastResult.SAME);
            return;
        }
        BallotCastEvent event = new BallotCastEvent(player, candidateId, before);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            casting.remove(id);
            done.accept(CastResult.CLOSED);
            return;
        }
        long electionId = snap.election().id();
        AddressCheck.Result address = addressCheck.check(player, electionId, settings());
        service.cast(electionId, new ElectionService.Voter(id, address.hash(), address.enforce()), candidateId)
                .whenComplete((result, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    casting.remove(id);
                    CastResult r = error != null || result == null ? CastResult.ERROR : result;
                    if (r.accepted() || r == CastResult.SAME) {
                        myBallots.put(id, candidateId);
                    }
                    if (player.isOnline()) {
                        message(player, r, candidateId);
                        if (r == CastResult.NEW) {
                            try {
                                Elements.CastBallot.fire(player, candidateId);
                            } catch (RuntimeException | LinkageError e) {
                                plugin.getLogger().log(Level.WARNING, "cast_ballot trigger failed", e);
                            }
                        }
                    }
                    if (r.accepted()) {
                        pollSoon();
                    }
                    done.accept(r);
                }));
    }

    private void message(Player player, CastResult result, String candidateId) {
        String key = switch (result) {
            case NEW -> "ballot-cast";
            case CHANGED -> "ballot-changed";
            case SAME -> "ballot-same";
            case CLOSED -> "election-closed";
            case PAUSED -> "election-paused";
            case NOT_CANDIDATE -> "ballot-unknown";
            case LOCKED -> "ballot-locked";
            case TOO_NEW -> "not-eligible-new";
            case LATE -> "not-eligible-late";
            case ADDRESS_LIMIT -> "not-eligible-address";
            case VOIDED -> "ballot-voided";
            case ERROR -> "ballot-error";
        };
        lang().send(player, key, "candidate", name(candidateId),
                "age", Durations.format(settings().minAccountAge));
    }

    // ---------------------------------------------------------------- display helpers

    public String name(String candidateId) {
        if (candidateId == null) {
            return lang().raw("none");
        }
        Candidate c = content().candidate(candidateId);
        return c == null ? candidateId : c.name();
    }

    public String perkName(String perkId) {
        Perk p = content().perk(perkId);
        return p == null ? perkId : p.name();
    }

    /** "42%", "17", or "?" depending on the results setting and turnout. */
    public String share(Snapshot snap, String candidateId) {
        int total = snap.totalBallots();
        int mine = snap.counts().getOrDefault(candidateId, 0);
        Settings s = settings();
        if (s.results == Settings.Results.HIDDEN || total < s.hideResultsBelow) {
            return lang().raw("results-hidden");
        }
        if (s.results == Settings.Results.COUNTS) {
            return Integer.toString(mine);
        }
        return total == 0 ? "0%" : Math.round(mine * 100.0 / total) + "%";
    }
}
