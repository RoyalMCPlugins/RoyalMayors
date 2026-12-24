package com.mystipixel.royalmayors.util;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DailyRotationTest {

    @Test
    void neverTheSameTwoDaysInARow() {
        for (int size = 2; size <= 9; size++) {
            for (long day = -400; day < 4000; day++) {
                assertNotEquals(DailyRotation.index(day, size), DailyRotation.index(day + 1, size),
                        "size " + size + " day " + day);
            }
        }
    }

    @Test
    void everyEntryComesUpAndTheAnswerIsStable() {
        Set<Integer> seen = new HashSet<>();
        for (long day = 20000; day < 20007; day++) {
            int i = DailyRotation.index(day, 7);
            assertTrue(i >= 0 && i < 7);
            assertEquals(i, DailyRotation.index(day, 7));
            seen.add(i);
        }
        assertTrue(seen.size() >= 6, "a week shows nearly every entry: " + seen);
        assertEquals(0, DailyRotation.index(12345, 1));
    }
}
