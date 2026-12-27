package com.mystipixel.royalmayors.api;

import com.mystipixel.royalmayors.modifier.ModifierRegistry;

import java.util.UUID;

/**
 * Read side of the {@code royal_modifier} effect, for other plugins. Only JDK types, so callers reach it by
 * reflection without a compile dependency. Every method returns a neutral value instead of throwing.
 *
 * <p>Keys in use: {@code auction_fee}, {@code auction_tax}, {@code bazaar_spread}, {@code bank_interest}, {@code upgrade_cost},
 * {@code garden_visitor_timer}, {@code garden_pest_rate}, and server-wide only: {@code contest_frequency},
 * {@code contest_medals}, {@code contest_brackets}. Any other key works the same way.
 */
public final class RoyalModifiers {

    public static final int VERSION = 1;

    private RoyalModifiers() {
    }

    /** Product of every active modifier for this key on this online player; 1.0 when none apply. */
    public static double multiplier(UUID player, String key) {
        try {
            return ModifierRegistry.multiplier(player, key);
        } catch (RuntimeException e) {
            return 1.0;
        }
    }

    /** Product of the sitting term's modifiers for this key, ignoring per-player conditions; 1.0 when none. */
    public static double serverMultiplier(String key) {
        try {
            return ModifierRegistry.serverMultiplier(key);
        } catch (RuntimeException e) {
            return 1.0;
        }
    }

    public static int version() {
        return VERSION;
    }
}
