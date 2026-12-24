package com.mystipixel.royalmayors.election;

import com.mystipixel.royalmayors.config.Candidate;
import com.mystipixel.royalmayors.config.Perk;
import org.bukkit.configuration.MemoryConfiguration;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrawAndTallyTest {

    private final Map<String, Perk> perks = new LinkedHashMap<>();
    private final Map<String, Candidate> candidates = new LinkedHashMap<>();
    private final BallotDraw.Settings settings = new BallotDraw.Settings(5, 3, 0.5, 4, List.of("jester"));

    DrawAndTallyTest() {
        for (int c = 0; c < 9; c++) {
            List<String> pool = List.of("p" + c + "a", "p" + c + "b", "p" + c + "c", "p" + c + "d");
            for (String p : pool) {
                perks.put(p, new Perk(p, p, List.of(), List.of(), List.of(), List.of(), !p.endsWith("d"), List.of(), new MemoryConfiguration()));
            }
            candidates.put("c" + c, new Candidate("c" + c, "C" + c, "", Candidate.Type.REGULAR, List.of(), pool, 1,
                    false, List.of(), 10));
        }
        perks.put("j1", new Perk("j1", "j1", List.of(), List.of(), List.of(), List.of(), false, List.of(), new MemoryConfiguration()));
        perks.put("j2", new Perk("j2", "j2", List.of(), List.of("MissingPlugin"), List.of(), List.of(), false, List.of(), new MemoryConfiguration()));
        candidates.put("jester", new Candidate("jester", "J", "", Candidate.Type.SPECIAL, List.of(), List.of("j1", "j2"),
                1, true, List.of(), 10));
    }

    @Test
    void drawsFiveWithoutOfficeHoldersAndUniqueSlots() {
        BallotDraw.Result r = BallotDraw.draw(candidates, perks, p -> true, Map.of(), Set.of("c0", "c1"), 1, 0,
                settings, new Random(1));
        assertTrue(r.enough());
        assertEquals(5, r.candidates().size());
        for (int i = 0; i < 5; i++) {
            DrawnCandidate d = r.candidates().get(i);
            assertEquals(i, d.slot());
            assertFalse(d.candidateId().equals("c0") || d.candidateId().equals("c1"));
            assertFalse(d.special());
            assertEquals(1, d.perks().size());
            assertFalse(d.ministerPerk().endsWith("d"), "minister: false perks are never drawn");
        }
    }

    @Test
    void specialEveryFourthElectionWithAllAvailablePerks() {
        BallotDraw.Result r = BallotDraw.draw(candidates, perks, p -> !p.equals("MissingPlugin"), Map.of(), Set.of(),
                4, 0, settings, new Random(2));
        DrawnCandidate jester = r.candidates().stream().filter(DrawnCandidate::special).findFirst().orElseThrow();
        assertEquals(List.of("j1"), jester.perks());
        assertNull(jester.ministerPerk());
        assertEquals(5, r.candidates().size());
    }

    @Test
    void perksGrowForLosersAndCertainlyAfterADrySpell() {
        Map<String, CandidateState> states = new HashMap<>();
        states.put("c2", new CandidateState("c2", List.of("p2a"), false));
        BallotDraw.Result r = BallotDraw.draw(candidates, perks, p -> true, states, Set.of(), 1, 0, settings, new Random(3));
        CandidateState grown = r.states().get("c2");
        assertEquals(2, grown.heldPerks().size());
        assertTrue(grown.gainedLastTime());
    }

    @Test
    void officeHoldersDoNotGrow() {
        Map<String, CandidateState> states = new HashMap<>();
        states.put("c2", new CandidateState("c2", List.of("p2a"), false));
        BallotDraw.Result r = BallotDraw.draw(candidates, perks, p -> true, states, Set.of("c2"), 1, 0, settings, new Random(3));
        assertEquals(List.of("p2a"), r.states().get("c2").heldPerks());
    }

    @Test
    void tooFewCandidatesMeansNoElectionAndNoGrowth() {
        Map<String, CandidateState> states = new HashMap<>();
        states.put("c2", new CandidateState("c2", List.of("p2a"), false));
        Set<String> office = Set.of("c0", "c1", "c3", "c4", "c5", "c6", "c7", "c8");
        BallotDraw.Result r = BallotDraw.draw(candidates, perks, p -> true, states, office, 1, 0, settings, new Random(4));
        assertFalse(r.enough());
        assertEquals(states, r.states());
    }

    @Test
    void tieGoesToTheEarlierSlot() {
        List<DrawnCandidate> ballot = List.of(
                new DrawnCandidate("a", List.of("x"), "mx", 0, false),
                new DrawnCandidate("b", List.of("y"), "my", 1, false),
                new DrawnCandidate("c", List.of("z"), "mz", 2, false));
        Tally.Result r = Tally.count(ballot, Map.of("b", 4, "c", 4, "a", 1), 3, false, new Random());
        assertEquals("b", r.mayor().candidateId());
        assertEquals("c", r.minister().candidateId());
        assertEquals(9, r.totalBallots());
    }

    @Test
    void specialInTopTwoMeansNoMinister() {
        List<DrawnCandidate> ballot = List.of(
                new DrawnCandidate("a", List.of("x"), "mx", 0, false),
                new DrawnCandidate("s", List.of("y"), null, 1, true));
        Tally.Result r = Tally.count(ballot, Map.of("a", 5, "s", 3), 0, false, new Random());
        assertEquals("a", r.mayor().candidateId());
        assertNull(r.minister());
    }

    @Test
    void lowTurnoutExtendsOrDrawsAtRandom() {
        List<DrawnCandidate> ballot = List.of(
                new DrawnCandidate("a", List.of("x"), "mx", 0, false),
                new DrawnCandidate("b", List.of("y"), "my", 1, false));
        assertEquals(Tally.Outcome.LOW_TURNOUT_EXTEND, Tally.count(ballot, Map.of("a", 1), 3, false, new Random()).outcome());
        Tally.Result random = Tally.count(ballot, Map.of("a", 1), 3, true, new Random(5));
        assertEquals(Tally.Outcome.LOW_TURNOUT_RANDOM, random.outcome());
        assertNull(random.minister());
    }

    @Test
    void runnerUpWithNoBallotsIsNotMinister() {
        List<DrawnCandidate> ballot = List.of(
                new DrawnCandidate("a", List.of("x"), "mx", 0, false),
                new DrawnCandidate("b", List.of("y"), "my", 1, false));
        assertNull(Tally.count(ballot, Map.of("a", 5), 0, false, new Random()).minister());
    }

    @Test
    void anyAndConflictListsDecideWhetherAPerkIsUsable() {
        Perk any = new Perk("a", "a", List.of(), List.of(), List.of("Bank", "Skyblock"), List.of(), true, List.of(),
                new MemoryConfiguration());
        Perk conflict = new Perk("c", "c", List.of(), List.of(), List.of(), List.of("Hunger"), true, List.of(),
                new MemoryConfiguration());
        assertTrue(any.usable(p -> p.equals("Skyblock")));
        assertTrue(!any.usable(p -> false));
        assertTrue(conflict.usable(p -> false));
        assertTrue(!conflict.usable(p -> p.equals("Hunger")));
    }
}
