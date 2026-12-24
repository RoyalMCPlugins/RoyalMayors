package com.mystipixel.royalmayors.election;

import com.mystipixel.royalmayors.storage.ElectionRow;
import com.mystipixel.royalmayors.storage.TermRow;

import java.util.List;
import java.util.Map;

/**
 * What every server shows, read from the database every few seconds: the latest election and its
 * candidates, the live counts while it is open, the term in office, and when the next election opens.
 * {@code joinCutoff} is whether the seen-before-open rule applies to that election: it does not while the
 * server waits for its first mayor, since nobody can have joined before the very first election opened.
 * {@code lastClosed} is the newest election that has ended (counted, extended or skipped), for announcements.
 */
public record Snapshot(
        ElectionRow election,
        List<DrawnCandidate> candidates,
        Map<String, Integer> counts,
        TermRow term,
        boolean paused,
        long dbNow,
        long localNow,
        long nextOpensAt,
        boolean joinCutoff,
        ElectionRow lastClosed
) {

    public static final Snapshot EMPTY = new Snapshot(null, List.of(), Map.of(), null, false, 0, 0, 0, false, null);

    public Snapshot {
        candidates = List.copyOf(candidates);
        counts = Map.copyOf(counts);
    }

    public boolean electionOpen() {
        return election != null && election.open() && dbNow >= election.opensAt() && dbNow < election.closesAt();
    }

    /** Now on the database clock, moved forward by the time passed locally since the read. */
    public long now() {
        return dbNow + Math.max(0, System.currentTimeMillis() - localNow);
    }

    public int totalBallots() {
        int total = 0;
        for (DrawnCandidate c : candidates) {
            total += counts.getOrDefault(c.candidateId(), 0);
        }
        return total;
    }

    public DrawnCandidate candidate(String id) {
        for (DrawnCandidate c : candidates) {
            if (c.candidateId().equals(id)) {
                return c;
            }
        }
        return null;
    }
}
