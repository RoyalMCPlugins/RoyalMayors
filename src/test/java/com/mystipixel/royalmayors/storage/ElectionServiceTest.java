package com.mystipixel.royalmayors.storage;

import com.mystipixel.royalcommon.storage.DbExecutor;
import com.mystipixel.royalcommon.storage.MainThread;
import com.mystipixel.royalmayors.config.Content;
import com.mystipixel.royalmayors.config.Settings;
import com.mystipixel.royalmayors.election.CastResult;
import com.mystipixel.royalmayors.election.DrawnCandidate;
import com.mystipixel.royalmayors.election.ElectionService;
import com.mystipixel.royalmayors.election.Snapshot;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElectionServiceTest {

    @TempDir
    Path dir;

    private Database db;
    private DbExecutor executor;
    private ElectionService service;
    private Store store;
    private Settings settings;
    private final Content content = new Content(Logger.getLogger("test"));

    @BeforeEach
    void setUp() throws Exception {
        Files.createDirectories(dir.resolve("perks"));
        Files.createDirectories(dir.resolve("candidates"));
        for (int i = 0; i < 6; i++) {
            Files.writeString(dir.resolve("perks/p" + i + ".yml"), "name: P" + i + "\neffects: []\n");
            Files.writeString(dir.resolve("candidates/c" + i + ".yml"),
                    "name: C" + i + "\ntype: regular\nperks: [p" + i + "]\n");
        }
        content.load(dir.toFile(), p -> true);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("""
                calendar:
                  time-zone: UTC
                  cycle-length: 14d
                  election-length: 7d
                ballot:
                  min-ballots: 0
                  hide-results-below: 0
                  specials:
                    every: 0
                eligibility:
                  min-playtime: 0
                  min-account-age: 0
                  seen-before-election-opened: false
                address-check:
                  max-ballots-per-address: 2
                """);
        settings = new Settings(yaml, Logger.getLogger("test"));
        HikariConfig hikari = new HikariConfig();
        hikari.setJdbcUrl("jdbc:sqlite:" + dir.resolve("test.db"));
        hikari.setMaximumPoolSize(1);
        db = Database.of(new HikariDataSource(hikari), "rm");
        store = new Store(db);
        executor = new DbExecutor("test", MainThread.direct(), Logger.getLogger("test"));
        service = new ElectionService(store, executor, "server-a", Logger.getLogger("test"), () -> settings,
                () -> content, p -> true);
    }

    @AfterEach
    void tearDown() {
        executor.shutdown(Duration.ofSeconds(5));
        db.close();
    }

    @Test
    void linkedAccountsShareTheirBallots() throws Exception {
        Snapshot snap = service.tick();
        long id = snap.election().id();
        String first = snap.candidates().get(0).candidateId();
        String second = snap.candidates().get(1).candidateId();
        UUID main = UUID.randomUUID();
        UUID alt = UUID.randomUUID();
        var asMain = new ElectionService.Voter(main, null, false, java.util.Set.of(alt));
        var asAlt = new ElectionService.Voter(alt, null, false, java.util.Set.of(main));

        assertEquals(CastResult.NEW, service.cast(id, asMain, first).get());
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("eligibility.min-account-age", "0");
        yaml.set("eligibility.seen-before-election-opened", false);
        yaml.set("eligibility.econguard.ballots-per-person", 1);
        Settings off = settings;
        settings = new Settings(yaml, Logger.getLogger("test"));
        assertEquals(CastResult.PERSON_LIMIT, service.cast(id, asAlt, second).get());
        assertEquals(CastResult.CHANGED, service.cast(id, asMain, second).get(), "your own ballot stays yours to change");
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(UUID.randomUUID(), null), first).get());
        settings = off;
        assertEquals(CastResult.NEW, service.cast(id, asAlt, second).get(), "off by default");
    }

    @Test
    void firstTickOpensAnElectionThatCanBeVotedAndCounted() throws Exception {
        Snapshot snap = service.tick();
        assertNotNull(snap.election());
        assertTrue(snap.electionOpen());
        assertEquals(5, snap.candidates().size());
        long id = snap.election().id();
        String first = snap.candidates().get(0).candidateId();
        String second = snap.candidates().get(1).candidateId();

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(a, "h1"), first).get());
        assertEquals(CastResult.SAME, service.cast(id, new ElectionService.Voter(a, "h1"), first).get());
        assertEquals(CastResult.CHANGED, service.cast(id, new ElectionService.Voter(a, "h1"), second).get());
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(b, "h1"), second).get());
        // a third account on the same address is refused
        assertEquals(CastResult.ADDRESS_LIMIT, service.cast(id, new ElectionService.Voter(c, "h1"), first).get());
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(c, "h2"), first).get());
        assertEquals(CastResult.NOT_CANDIDATE, service.cast(id, new ElectionService.Voter(c, "h2"), "nobody").get());

        assertEquals("ok", service.forceEnd("test").get());
        Snapshot after = service.tick();
        assertEquals(ElectionRow.TALLIED, after.election().status());
        assertEquals(second, after.term().mayor());
        assertEquals(first, after.term().minister());
        assertEquals(3, after.election().total());
        // ballots after the count are refused
        assertEquals(CastResult.CLOSED, service.cast(id, new ElectionService.Voter(UUID.randomUUID(), null), first).get());
        // the next election is scheduled, not open
        assertTrue(after.nextOpensAt() > 0);
        assertTrue(!after.electionOpen());
    }

    @Test
    void sittingMayorAndMinisterSitOutTheNextBallot() throws Exception {
        Snapshot snap = service.tick();
        long id = snap.election().id();
        DrawnCandidate one = snap.candidates().get(0);
        DrawnCandidate two = snap.candidates().get(1);
        service.cast(id, new ElectionService.Voter(UUID.randomUUID(), null), one.candidateId()).get();
        service.cast(id, new ElectionService.Voter(UUID.randomUUID(), null), one.candidateId()).get();
        service.cast(id, new ElectionService.Voter(UUID.randomUUID(), null), two.candidateId()).get();
        service.forceEnd("test").get();
        service.tick();
        assertEquals("ok", service.startNow("test", Duration.ofMinutes(10)).get());
        Snapshot next = service.snapshot();
        assertEquals(4, next.candidates().size());
        for (DrawnCandidate d : next.candidates()) {
            assertTrue(!d.candidateId().equals(one.candidateId()) && !d.candidateId().equals(two.candidateId()));
        }
    }

    @Test
    void pauseStopsBallotsAndVoidedBallotsDoNotCount() throws Exception {
        Snapshot snap = service.tick();
        long id = snap.election().id();
        String cand = snap.candidates().get(0).candidateId();
        UUID a = UUID.randomUUID();
        service.cast(id, new ElectionService.Voter(a, null), cand).get();
        assertEquals("ok", service.voidBallot("test", a).get());
        assertNull(service.ballotOf(id, a).get());
        assertEquals(0, service.snapshot().totalBallots());
        // a ballot voided by staff bars that account for this election
        assertEquals(CastResult.VOIDED, service.cast(id, new ElectionService.Voter(a, null), cand).get());
        UUID b = UUID.randomUUID();
        service.pause("test", true).get();
        assertEquals(CastResult.PAUSED, service.cast(id, new ElectionService.Voter(b, null), cand).get());
        service.pause("test", false).get();
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(b, null), cand).get());
    }

    @Test
    void skipKeepsTheMayorAndSetMayorAppoints() throws Exception {
        service.tick();
        assertEquals("ok", service.setMayor("test", "c3", "c4").get());
        Snapshot snap = service.snapshot();
        assertEquals("c3", snap.term().mayor());
        assertEquals("c4", snap.term().minister());
        assertEquals("admin", snap.term().source());
        assertEquals("ok", service.skip("test").get());
        Snapshot after = service.tick();
        assertEquals(ElectionRow.SKIPPED, after.election().status());
        assertEquals("c3", after.term().mayor());
    }

    @Test
    void lowTurnoutExtendsTheTerm() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("ballot:\n  min-ballots: 5\n  specials:\n    every: 0\neligibility:\n  min-account-age: 0\n"
                + "  seen-before-election-opened: false\n");
        settings = new Settings(yaml, Logger.getLogger("test"));
        Snapshot snap = service.tick();
        assertEquals("ok", service.setMayor("test", "c5", null).get());
        service.cast(snap.election().id(), new ElectionService.Voter(UUID.randomUUID(), null),
                snap.candidates().get(0).candidateId()).get();
        service.forceEnd("test").get();
        Snapshot after = service.tick();
        assertEquals(ElectionRow.EXTENDED, after.election().status());
        assertEquals("c5", after.term().mayor());
    }

    @Test
    void withNobodyInOfficeOneBallotElects() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("ballot:\n  min-ballots: 5\n  specials:\n    every: 0\neligibility:\n  min-account-age: 0\n"
                + "  seen-before-election-opened: false\n");
        settings = new Settings(yaml, Logger.getLogger("test"));
        Snapshot snap = service.tick();
        String cand = snap.candidates().get(0).candidateId();
        service.cast(snap.election().id(), new ElectionService.Voter(UUID.randomUUID(), null), cand).get();
        service.forceEnd("test").get();
        Snapshot after = service.tick();
        assertEquals(ElectionRow.TALLIED, after.election().status());
        assertEquals(cand, after.term().mayor());
    }

    @Test
    void withNobodyInOfficeAnEmptyElectionOpensAgainAtOnce() throws Exception {
        Snapshot snap = service.tick();
        long first = snap.election().id();
        service.forceEnd("test").get();
        // the count finds no ballots, and with nobody in office the next election opens in the same step
        Snapshot again = service.tick();
        assertEquals(ElectionRow.EXTENDED,
                store.database().tx().inTransaction(tx -> store.election(tx, first)).status());
        assertTrue(again.election().open());
        assertTrue(again.election().id() > first);
        assertTrue(again.election().opensAt() <= System.currentTimeMillis() + 1000);
    }

    @Test
    void theCountedElectionReplacesAnAppointedMayor() throws Exception {
        Snapshot snap = service.tick();
        String cand = snap.candidates().get(0).candidateId();
        service.cast(snap.election().id(), new ElectionService.Voter(UUID.randomUUID(), null), cand).get();
        String other = cand.equals("c5") ? "c4" : "c5";
        assertEquals("ok", service.setMayor("test", other, null).get());
        service.forceEnd("test").get();
        Snapshot after = service.tick();
        assertEquals(cand, after.term().mayor());
    }

    @Test
    void adminCommandsDoNotTouchACountedElection() throws Exception {
        Snapshot snap = service.tick();
        service.cast(snap.election().id(), new ElectionService.Voter(UUID.randomUUID(), null),
                snap.candidates().get(0).candidateId()).get();
        service.forceEnd("test").get();
        service.tick();
        assertEquals("no-election", service.skip("test").get());
        assertEquals("no-election", service.reroll("test").get());
        assertEquals("no-election", service.forceEnd("test").get());
        ElectionRow row = store.database().tx().inTransaction(tx -> store.election(tx, snap.election().id()));
        assertEquals(ElectionRow.TALLIED, row.status());
    }

    @Test
    void aRerollLetsPlayersChooseAgainButKeepsStaffVoids() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("ballot:\n  size: 3\n  specials:\n    every: 0\neligibility:\n  min-account-age: 0\n"
                + "  seen-before-election-opened: false\n");
        settings = new Settings(yaml, Logger.getLogger("test"));
        Snapshot snap = service.tick();
        long id = snap.election().id();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        service.cast(id, new ElectionService.Voter(a, null), snap.candidates().get(0).candidateId()).get();
        service.cast(id, new ElectionService.Voter(b, null), snap.candidates().get(0).candidateId()).get();
        assertEquals("ok", service.voidBallot("test", b).get());
        assertEquals("1", service.reroll("test").get());
        Snapshot after = service.snapshot();
        assertEquals(0, after.totalBallots());
        String cand = after.candidates().get(0).candidateId();
        assertEquals(CastResult.CHANGED, service.cast(id, new ElectionService.Voter(a, null), cand).get());
        assertEquals(CastResult.VOIDED, service.cast(id, new ElectionService.Voter(b, null), cand).get());
    }

    @Test
    void aVoidedBallotFreesItsAddressSlot() throws Exception {
        Snapshot snap = service.tick();
        long id = snap.election().id();
        String cand = snap.candidates().get(0).candidateId();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        service.cast(id, new ElectionService.Voter(a, "h1"), cand).get();
        service.cast(id, new ElectionService.Voter(b, "h1"), cand).get();
        assertEquals(CastResult.ADDRESS_LIMIT, service.cast(id, new ElectionService.Voter(c, "h1"), cand).get());
        assertEquals("ok", service.voidBallot("test", a).get());
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(c, "h1"), cand).get());
    }

    @Test
    void aHashStoredWithoutEnforcementStillCountsLater() throws Exception {
        Snapshot snap = service.tick();
        long id = snap.election().id();
        String cand = snap.candidates().get(0).candidateId();
        service.cast(id, new ElectionService.Voter(UUID.randomUUID(), "h1", false), cand).get();
        service.cast(id, new ElectionService.Voter(UUID.randomUUID(), "h1", false), cand).get();
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(UUID.randomUUID(), "h1", false), cand).get());
        assertEquals(CastResult.ADDRESS_LIMIT,
                service.cast(id, new ElectionService.Voter(UUID.randomUUID(), "h1", true), cand).get());
    }

    @Test
    void accountAgeIsCheckedInsideTheCast() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("ballot:\n  specials:\n    every: 0\neligibility:\n  min-account-age: 1d\n");
        settings = new Settings(yaml, Logger.getLogger("test"));
        Snapshot snap = service.tick();
        UUID fresh = UUID.randomUUID();
        UUID old = UUID.randomUUID();
        service.seen(fresh, 0).get();
        service.seen(old, System.currentTimeMillis() - Duration.ofDays(30).toMillis()).get();
        String cand = snap.candidates().get(0).candidateId();
        assertEquals(CastResult.TOO_NEW, service.cast(snap.election().id(), new ElectionService.Voter(fresh, null), cand).get());
        assertEquals(CastResult.NEW, service.cast(snap.election().id(), new ElectionService.Voter(old, null), cand).get());
    }

    private void onlyTwoCandidates() throws Exception {
        Path two = dir.resolve("two");
        Files.createDirectories(two.resolve("perks"));
        Files.createDirectories(two.resolve("candidates"));
        for (int i = 0; i < 2; i++) {
            Files.writeString(two.resolve("perks/p" + i + ".yml"), "name: P" + i + "\neffects: []\n");
            Files.writeString(two.resolve("candidates/c" + i + ".yml"),
                    "name: C" + i + "\ntype: regular\nperks: [p" + i + "]\n");
        }
        content.load(two.toFile(), p -> true);
    }

    private int electionRows() throws Exception {
        return store.database().tx().inTransaction(tx -> store.electionCount(tx));
    }

    @Test
    void tooFewCandidatesStoresNothingAndOpensOnceThereAreEnough() throws Exception {
        onlyTwoCandidates();
        for (int i = 0; i < 5; i++) {
            assertNull(service.tick().election());
        }
        assertEquals(0, electionRows());
        content.load(dir.toFile(), p -> true);
        Snapshot snap = service.tick();
        assertTrue(snap.electionOpen());
        assertEquals(1, snap.election().number());
    }

    @Test
    void aRefusedStartUsesUpNothing() throws Exception {
        Snapshot snap = service.tick();
        service.cast(snap.election().id(), new ElectionService.Voter(UUID.randomUUID(), null),
                snap.candidates().get(0).candidateId()).get();
        service.forceEnd("test").get();
        service.tick();
        int before = electionRows();
        onlyTwoCandidates();
        assertEquals("not-enough", service.startNow("test", Duration.ofMinutes(10)).get());
        assertEquals(before, electionRows());
        assertEquals(ElectionRow.TALLIED, service.snapshot().election().status());
    }

    @Test
    void skippingWithNobodyInOfficeDoesNotReopenAtOnce() throws Exception {
        service.tick();
        assertEquals("ok-no-mayor", service.skip("test").get());
        Snapshot after = service.tick();
        assertEquals(ElectionRow.SKIPPED, after.election().status());
        assertTrue(after.nextOpensAt() > System.currentTimeMillis() + Duration.ofDays(1).toMillis());
    }

    @Test
    void anEmptyElectionPurgesOldBallots() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("ballot:\n  keep-ballots-for: 1\n  specials:\n    every: 0\neligibility:\n"
                + "  min-account-age: 0\n  seen-before-election-opened: false\n");
        settings = new Settings(yaml, Logger.getLogger("test"));
        Snapshot snap = service.tick();
        long first = snap.election().id();
        service.cast(first, new ElectionService.Voter(UUID.randomUUID(), "h1"), snap.candidates().get(0).candidateId()).get();
        service.forceEnd("test").get();
        service.tick();
        assertEquals("ok", service.startNow("test", Duration.ofMinutes(10)).get());
        service.forceEnd("test").get();
        service.tick();
        assertEquals(ElectionRow.EXTENDED,
                store.database().tx().inTransaction(tx -> store.election(tx, first + 1)).status());
        assertEquals(0, (int) store.database().tx().inTransaction(tx -> store.counts(tx, first)).values().stream()
                .mapToInt(Integer::intValue).sum());
    }

    @Test
    void theFirstElectionOnANewServerAcceptsPlayersWhoJoinedAfterItOpened() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("ballot:\n  min-ballots: 0\n  specials:\n    every: 0\neligibility:\n  min-account-age: 0\n"
                + "  seen-before-election-opened: true\n");
        settings = new Settings(yaml, Logger.getLogger("test"));
        Snapshot snap = service.tick();
        assertTrue(!snap.joinCutoff());
        long id = snap.election().id();
        String cand = snap.candidates().get(0).candidateId();
        UUID late = UUID.randomUUID();
        service.seen(late, System.currentTimeMillis() + 1000).get();
        assertEquals(CastResult.NEW, service.cast(id, new ElectionService.Voter(late, null), cand).get());
        service.forceEnd("test").get();
        service.tick();

        // once a mayor has taken office, the rule applies again
        assertEquals("ok", service.startNow("test", Duration.ofMinutes(10)).get());
        Snapshot next = service.snapshot();
        assertTrue(next.joinCutoff());
        UUID newcomer = UUID.randomUUID();
        service.seen(newcomer, System.currentTimeMillis() + 60_000).get();
        UUID regular = UUID.randomUUID();
        service.seen(regular, System.currentTimeMillis() - Duration.ofDays(30).toMillis()).get();
        String other = next.candidates().get(0).candidateId();
        assertEquals(CastResult.LATE,
                service.cast(next.election().id(), new ElectionService.Voter(newcomer, null), other).get());
        assertEquals(CastResult.NEW,
                service.cast(next.election().id(), new ElectionService.Voter(regular, null), other).get());
    }

    @Test
    void anAppointedMayorDoesNotLockPlayersOutOfTheFirstElection() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("ballot:\n  specials:\n    every: 0\neligibility:\n  min-account-age: 0\n"
                + "  seen-before-election-opened: true\n");
        settings = new Settings(yaml, Logger.getLogger("test"));
        Snapshot snap = service.tick();
        assertEquals("ok", service.setMayor("test", "c3", null).get());
        UUID late = UUID.randomUUID();
        service.seen(late, System.currentTimeMillis() + 1000).get();
        String cand = snap.candidates().get(0).candidateId();
        assertTrue(!service.snapshot().joinCutoff());
        assertEquals(CastResult.NEW, service.cast(snap.election().id(), new ElectionService.Voter(late, null), cand).get());
    }

    @Test
    void timeSpentPausedIsAddedBackToTheElection() throws Exception {
        Snapshot snap = service.tick();
        long closes = snap.election().closesAt();
        assertEquals("paused", service.pause("test", true).get());
        assertEquals("already-paused", service.pause("test", true).get());
        assertEquals("paused", service.forceEnd("test").get());
        Thread.sleep(50);
        assertEquals("resumed", service.pause("test", false).get());
        assertEquals("not-paused", service.pause("test", false).get());
        long after = service.snapshot().election().closesAt();
        assertTrue(after >= closes + 40, "closes later by the paused time");
    }

    @Test
    void oneCandidateCannotBeMayorAndMinister() throws Exception {
        service.tick();
        assertEquals("same", service.setMayor("test", "c3", "c3").get());
    }

    @Test
    void aStaffVoidIsVisibleToTheMenus() throws Exception {
        Snapshot snap = service.tick();
        UUID a = UUID.randomUUID();
        service.cast(snap.election().id(), new ElectionService.Voter(a, null), snap.candidates().get(0).candidateId()).get();
        service.voidBallot("test", a).get();
        assertEquals(ElectionService.BARRED, service.ballotRaw(snap.election().id(), a).get());
    }

    @Test
    void aResultIsClaimedOncePerElection() throws Exception {
        UUID a = UUID.randomUUID();
        assertTrue(service.claimResult(a, 5).get());
        assertFalse(service.claimResult(a, 5).get());
        assertFalse(service.claimResult(a, 4).get(), "an older election never shows again");
        assertTrue(service.claimResult(a, 6).get());
    }
}
