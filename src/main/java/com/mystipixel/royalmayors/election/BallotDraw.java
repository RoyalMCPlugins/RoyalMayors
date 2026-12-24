package com.mystipixel.royalmayors.election;

import com.mystipixel.royalmayors.config.Candidate;
import com.mystipixel.royalmayors.config.Content;
import com.mystipixel.royalmayors.config.Perk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Draws the candidates for one election. Pure logic with no Bukkit or database access, so it is tested on
 * its own. The caller stores the result in one transaction.
 *
 * <p>Order of work: perks grow for every regular candidate not in office, then the specials rotation is
 * checked, then regulars are drawn by weight, then the ballot order is shuffled. Ties at the count are
 * settled by that order.
 */
public final class BallotDraw {

    public record Settings(
            int ballotSize,
            int minCandidates,
            double growthChance,
            int specialInterval,
            List<String> specialRotation
    ) {
    }

    public record Result(
            List<DrawnCandidate> candidates,
            Map<String, CandidateState> states,
            int rotationIndex,
            boolean enough
    ) {
    }

    private BallotDraw() {
    }

    public static Result draw(
            Map<String, Candidate> candidates,
            Map<String, Perk> perks,
            Predicate<String> pluginPresent,
            Map<String, CandidateState> states,
            Set<String> inOffice,
            int electionNumber,
            int rotationIndex,
            Settings settings,
            Random random
    ) {
        return draw(candidates, perks, pluginPresent, states, inOffice, electionNumber, rotationIndex, settings,
                random, true);
    }

    /**
     * As {@link #draw(Map, Map, Predicate, Map, Set, int, int, Settings, Random)}; with {@code grow} false the
     * held perks are used as they are (a reroll of a ballot whose growth was already rolled when it opened).
     */
    public static Result draw(
            Map<String, Candidate> candidates,
            Map<String, Perk> perks,
            Predicate<String> pluginPresent,
            Map<String, CandidateState> states,
            Set<String> inOffice,
            int electionNumber,
            int rotationIndex,
            Settings settings,
            Random random,
            boolean grow
    ) {
        Map<String, CandidateState> newStates = new LinkedHashMap<>(states);

        // 1. perk growth, for every regular not in office, drawn or not
        for (Candidate candidate : candidates.values()) {
            if (candidate.special()) {
                continue;
            }
            List<String> pool = validPerks(candidate.perks(), perks, pluginPresent);
            if (pool.isEmpty()) {
                continue;
            }
            CandidateState state = newStates.get(candidate.id());
            if (state == null) {
                state = new CandidateState(candidate.id(), pick(pool, candidate.startingPerks(), random), true);
                newStates.put(candidate.id(), state);
                continue;
            }
            if (inOffice.contains(candidate.id()) || !grow) {
                continue;
            }
            List<String> held = new ArrayList<>(state.heldPerks());
            held.retainAll(pool);
            List<String> missing = new ArrayList<>(pool);
            missing.removeAll(held);
            boolean gained = false;
            if (!missing.isEmpty()) {
                boolean certain = !state.gainedLastTime();
                if (certain || random.nextDouble() < settings.growthChance()) {
                    held.add(missing.get(random.nextInt(missing.size())));
                    gained = true;
                }
            }
            if (held.isEmpty()) {
                held = pick(pool, candidate.startingPerks(), random);
            }
            newStates.put(candidate.id(), new CandidateState(candidate.id(), held, gained));
        }

        List<DrawnCandidate> drawn = new ArrayList<>();
        int size = Math.max(1, settings.ballotSize());

        // 2. a special takes one slot every Nth election, in rotation order
        int nextRotation = rotationIndex;
        Candidate special = null;
        List<String> rotation = settings.specialRotation();
        if (settings.specialInterval() > 0 && !rotation.isEmpty() && electionNumber % settings.specialInterval() == 0) {
            for (int step = 0; step < rotation.size(); step++) {
                int index = Math.floorMod(rotationIndex + step, rotation.size());
                Candidate maybe = candidates.get(rotation.get(index));
                nextRotation = index + 1;
                if (maybe != null && maybe.special() && !inOffice.contains(maybe.id())
                        && Content.available(maybe.requiresPlugins(), pluginPresent)
                        && !validPerks(maybe.perks(), perks, pluginPresent).isEmpty()) {
                    special = maybe;
                    break;
                }
            }
            nextRotation = Math.floorMod(nextRotation, rotation.size());
        }

        // 3. regulars by weight, without repeats
        List<Candidate> eligible = new ArrayList<>();
        for (Candidate candidate : candidates.values()) {
            if (candidate.special() || inOffice.contains(candidate.id())) {
                continue;
            }
            if (!Content.available(candidate.requiresPlugins(), pluginPresent)) {
                continue;
            }
            CandidateState state = newStates.get(candidate.id());
            // held perks are checked again, so a candidate whose perks all need a removed plugin sits out
            if (state == null || usableHeld(state, candidate, perks, pluginPresent).isEmpty()) {
                continue;
            }
            eligible.add(candidate);
        }
        int regularSlots = size - (special == null ? 0 : 1);
        List<Candidate> chosen = new ArrayList<>();
        while (chosen.size() < regularSlots && !eligible.isEmpty()) {
            int total = 0;
            for (Candidate candidate : eligible) {
                total += candidate.weight();
            }
            int roll = random.nextInt(total);
            for (int i = 0; i < eligible.size(); i++) {
                roll -= eligible.get(i).weight();
                if (roll < 0) {
                    chosen.add(eligible.remove(i));
                    break;
                }
            }
        }

        for (Candidate candidate : chosen) {
            List<String> held = usableHeld(newStates.get(candidate.id()), candidate, perks, pluginPresent);
            List<String> ministerPool = new ArrayList<>();
            for (String id : validPerks(candidate.perks(), perks, pluginPresent)) {
                if (perks.get(id).minister()) {
                    ministerPool.add(id);
                }
            }
            String minister = ministerPool.isEmpty() ? null : ministerPool.get(random.nextInt(ministerPool.size()));
            drawn.add(new DrawnCandidate(candidate.id(), held, minister, 0, false));
        }
        if (special != null) {
            List<String> specialPerks = special.allPerks()
                    ? validPerks(special.perks(), perks, pluginPresent)
                    : pick(validPerks(special.perks(), perks, pluginPresent), special.startingPerks(), random);
            drawn.add(new DrawnCandidate(special.id(), specialPerks, null, 0, true));
        }

        // 4. ballot order, which also settles ties
        Collections.shuffle(drawn, random);
        List<DrawnCandidate> ordered = new ArrayList<>();
        for (int i = 0; i < drawn.size(); i++) {
            DrawnCandidate c = drawn.get(i);
            ordered.add(new DrawnCandidate(c.candidateId(), c.perks(), c.ministerPerk(), i, c.special()));
        }

        boolean enough = ordered.size() >= Math.max(2, settings.minCandidates());
        // a ballot that does not run must not move the rotation or count as a perk roll
        if (!enough) {
            return new Result(List.of(), states, rotationIndex, false);
        }
        return new Result(ordered, newStates, nextRotation, true);
    }

    /** The state a winner starts again from: a fresh random set of their starting size. */
    public static CandidateState reset(Candidate candidate, Map<String, Perk> perks,
                                       Predicate<String> pluginPresent, Random random) {
        List<String> pool = validPerks(candidate.perks(), perks, pluginPresent);
        return new CandidateState(candidate.id(), pick(pool, candidate.startingPerks(), random), true);
    }

    /** The perks a candidate holds that can still work here. */
    public static List<String> usableHeld(CandidateState state, Candidate candidate, Map<String, Perk> perks,
                                          Predicate<String> pluginPresent) {
        List<String> held = new ArrayList<>(state.heldPerks());
        held.retainAll(validPerks(candidate.perks(), perks, pluginPresent));
        return held;
    }

    public static List<String> validPerks(List<String> ids, Map<String, Perk> perks, Predicate<String> pluginPresent) {
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            Perk perk = perks.get(id);
            if (perk != null && !out.contains(id) && perk.usable(pluginPresent)) {
                out.add(id);
            }
        }
        return out;
    }

    private static List<String> pick(List<String> pool, int count, Random random) {
        List<String> copy = new ArrayList<>(pool);
        Collections.shuffle(copy, random);
        return new ArrayList<>(copy.subList(0, Math.min(count, copy.size())));
    }

    /** For tests and callers that need a mutable copy keyed by id. */
    public static Map<String, CandidateState> index(List<CandidateState> states) {
        Map<String, CandidateState> out = new HashMap<>();
        for (CandidateState state : states) {
            out.put(state.candidateId(), state);
        }
        return out;
    }
}
