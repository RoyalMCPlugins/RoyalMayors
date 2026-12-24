package com.mystipixel.royalmayors.election;

import com.mystipixel.royalmayors.config.Settings;
import com.mystipixel.royalmayors.storage.ElectionRow;
import com.mystipixel.royalmayors.storage.TermRow;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NextWindowTest {

    // grid closes every 14 days from 2027-01-01 18:00 UTC; voting runs the last 7 days of each cycle
    private final Settings settings = settings();
    private final TermRow term = new TermRow(1, 1L, "c1", null, List.of(), null, 0, "election");

    private static Settings settings() {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString("calendar:\n  time-zone: UTC\n  anchor: 2027-01-01T18:00\n  cycle-length: 14d\n"
                    + "  election-length: 7d\n");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return new Settings(yaml, Logger.getLogger("test"));
    }

    private static Instant at(int month, int day, int hour) {
        return ZonedDateTime.of(2027, month, day, hour, 0, 0, 0, ZoneOffset.UTC).toInstant();
    }

    private static ElectionRow row(String status, Instant opens, Instant closes) {
        return new ElectionRow(1, 1, opens.toEpochMilli(), closes.toEpochMilli(), status, 0, null, null, 0);
    }

    @Test
    void anElectionOpensOnTimeWhenTheServerIsUp() {
        ElectionRow last = row(ElectionRow.TALLIED, at(1, 8, 18), at(1, 15, 18));
        Instant[] w = ElectionService.nextWindow(last, term, false, at(1, 22, 18), settings);
        assertEquals(at(1, 22, 18), w[0]);
        assertEquals(at(1, 29, 18), w[1]);
    }

    @Test
    void aServerBackForTheLastFewHoursOfVotingWaitsForTheNextElection() {
        ElectionRow last = row(ElectionRow.TALLIED, at(1, 8, 18), at(1, 15, 18));
        // the window ran Jan 22 to Jan 29; the server comes back on Jan 29 at noon
        Instant[] w = ElectionService.nextWindow(last, term, false, at(1, 29, 12), settings);
        assertEquals(at(2, 12, 18), w[1]);
        assertTrue(w[0].isAfter(at(1, 29, 12)));
    }

    @Test
    void aServerBackEarlyInTheWindowStillOpensIt() {
        ElectionRow last = row(ElectionRow.TALLIED, at(1, 8, 18), at(1, 15, 18));
        Instant[] w = ElectionService.nextWindow(last, term, false, at(1, 24, 12), settings);
        assertEquals(at(1, 29, 18), w[1]);
        assertTrue(!w[0].isAfter(at(1, 24, 12)));
    }

    @Test
    void aCancelledFirstElectionWaitsForTheNextSlot() {
        Instant now = at(1, 3, 12);
        ElectionRow skipped = row(ElectionRow.SKIPPED, at(1, 3, 10), at(1, 15, 18));
        Instant[] w = ElectionService.nextWindow(skipped, null, true, now, settings);
        assertTrue(w[0].isAfter(now), "must not open again at once");
        assertTrue(!w[0].isBefore(at(1, 15, 18)), "opens after the cancelled election would have closed");
        assertEquals(at(1, 29, 18), w[1]);
    }

    @Test
    void anEmptyFirstElectionOpensAgainAtOnce() {
        Instant now = at(1, 15, 19);
        ElectionRow empty = row(ElectionRow.EXTENDED, at(1, 3, 10), at(1, 15, 18));
        Instant[] w = ElectionService.nextWindow(empty, null, false, now, settings);
        assertEquals(now, w[0]);
    }

    @Test
    void aSkipLeftByAnOlderVersionDoesNotDelayTheFirstElection() {
        Instant now = at(1, 3, 12);
        ElectionRow skipped = row(ElectionRow.SKIPPED, at(1, 3, 10), at(1, 15, 18));
        assertEquals(now, ElectionService.nextWindow(skipped, null, false, now, settings)[0]);
    }

    @Test
    void aCancelledFirstElectionWhoseNextSlotIsMostlyGoneOpensNow() {
        // cancelled election would have closed Jan 15; its next slot runs Jan 22 to Jan 29
        Instant now = at(1, 28, 12);
        ElectionRow skipped = row(ElectionRow.SKIPPED, at(1, 3, 10), at(1, 15, 18));
        assertEquals(now, ElectionService.nextWindow(skipped, null, true, now, settings)[0]);
    }

    @Test
    void votingAsLongAsTheCycleStillMovesOn() {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString("calendar:\n  time-zone: America/Chicago\n  anchor: 2027-01-01T18:00\n"
                    + "  cycle-length: 7d\n  election-length: 7d\n");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Settings same = new Settings(yaml, Logger.getLogger("test"));
        // closes every Friday 18:00 Chicago time (00:00 UTC Saturday before the March 14 change)
        ElectionRow last = row(ElectionRow.TALLIED, at(2, 27, 0), at(3, 6, 0));
        Instant now = at(3, 6, 0).plusSeconds(60);
        Instant[] w = ElectionService.nextWindow(last, term, false, now, same);
        assertEquals(at(3, 13, 0), w[1]);
        assertTrue(!w[0].isAfter(now), "the next election opens as the last one closes");
        // across the daylight saving change the closing hour stays 18:00 local
        ElectionRow after = row(ElectionRow.TALLIED, at(3, 6, 0), at(3, 13, 0));
        Instant[] w2 = ElectionService.nextWindow(after, term, false, at(3, 13, 0).plusSeconds(60), same);
        assertEquals(at(3, 19, 23), w2[1]);
    }
}
