package com.mystipixel.royalmayors.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Which entry of a daily perk is active on a day. Every block of {@code size} days is a shuffled order of all
 * entries, and the first day of a block never repeats the last day of the block before, so no entry runs two
 * days in a row. Depends only on the day, so a restart picks the same entry.
 */
public final class DailyRotation {

    private DailyRotation() {
    }

    public static int index(long epochDay, int size) {
        if (size <= 1) {
            return 0;
        }
        if (size == 2) {
            return (int) Math.floorMod(epochDay, 2L); // a swap below would move the last day of a block of two
        }
        long block = Math.floorDiv(epochDay, size);
        int pos = (int) Math.floorMod(epochDay, (long) size);
        int[] order = order(block, size);
        if (pos <= 1) {
            int[] before = order(block - 1, size);
            if (order[0] == before[size - 1]) {
                int swap = order[0];
                order[0] = order[1];
                order[1] = swap;
            }
        }
        return order[pos];
    }

    private static int[] order(long block, int size) {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            list.add(i);
        }
        Collections.shuffle(list, new Random(block * 0x9E3779B97F4A7C15L + size));
        int[] out = new int[size];
        for (int i = 0; i < size; i++) {
            out[i] = list.get(i);
        }
        return out;
    }
}
