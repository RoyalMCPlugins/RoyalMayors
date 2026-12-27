package com.mystipixel.royalmayors.modifier;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Live values of every {@code royal_modifier} effect. Per player: filled by the effect as libreforge
 * enables and disables it on each player. Server-wide: set by the perk layer from the sitting term's perks,
 * ignoring per-player conditions.
 *
 * <p>Every result is clamped to [{@link #FLOOR}, {@link #CEILING}], so no modifier can ever reach zero.
 */
public final class ModifierRegistry {

    public static final double FLOOR = 0.05;
    public static final double CEILING = 20.0;

    /** Keys the Royal plugins read for each player. */
    public static final List<String> PLAYER_KEYS = List.of("auction_fee", "auction_tax", "bazaar_spread",
            "bank_interest", "upgrade_cost", "garden_visitor_timer", "garden_pest_rate");
    /** Keys that are only read for the whole server. */
    public static final List<String> SERVER_KEYS = List.of("contest_frequency", "contest_medals", "contest_brackets");

    // player -> effect instance id -> (key, multiplier)
    private static final Map<UUID, Map<UUID, Entry>> PLAYERS = new ConcurrentHashMap<>();
    private static volatile Map<String, Double> server = Map.of();

    private record Entry(String key, double multiplier) {
    }

    private ModifierRegistry() {
    }

    public static void put(UUID player, UUID instance, String key, double multiplier) {
        if (player == null || instance == null || key == null || !Double.isFinite(multiplier)) {
            return;
        }
        PLAYERS.computeIfAbsent(player, ignored -> new ConcurrentHashMap<>())
                .put(instance, new Entry(normalise(key), multiplier));
    }

    public static void remove(UUID player, UUID instance) {
        if (player == null || instance == null) {
            return;
        }
        PLAYERS.computeIfPresent(player, (ignored, map) -> {
            map.remove(instance);
            return map.isEmpty() ? null : map;
        });
    }

    public static void forget(UUID player) {
        if (player != null) {
            PLAYERS.remove(player);
        }
    }

    public static void clearPlayers() {
        PLAYERS.clear();
    }

    public static void setServer(Map<String, Double> values) {
        Map<String, Double> copy = new ConcurrentHashMap<>();
        values.forEach((k, v) -> {
            if (k != null && v != null && Double.isFinite(v)) {
                copy.merge(normalise(k), v, (a, b) -> a * b);
            }
        });
        server = Map.copyOf(copy);
    }

    public static Map<String, Double> serverValues() {
        return server;
    }

    public static double multiplier(UUID player, String key) {
        if (player == null || key == null) {
            return 1.0;
        }
        Map<UUID, Entry> entries = PLAYERS.get(player);
        if (entries == null || entries.isEmpty()) {
            return 1.0;
        }
        String wanted = normalise(key);
        double product = 1.0;
        for (Entry entry : entries.values()) {
            if (entry.key.equals(wanted)) {
                product *= entry.multiplier;
            }
        }
        return clamp(product);
    }

    public static double serverMultiplier(String key) {
        if (key == null) {
            return 1.0;
        }
        Double value = server.get(normalise(key));
        return value == null ? 1.0 : clamp(value);
    }

    /** Every known key with its server-wide value, then any other key a perk uses. */
    public static String describeServer() {
        Set<String> keys = new LinkedHashSet<>(PLAYER_KEYS);
        keys.addAll(SERVER_KEYS);
        keys.addAll(new TreeSet<>(server.keySet()));
        return keys.stream().map(key -> key + "=" + serverMultiplier(key)).collect(Collectors.joining(", "));
    }

    public static String describe(UUID player) {
        return PLAYER_KEYS.stream().map(key -> key + "=" + multiplier(player, key)).collect(Collectors.joining(", "));
    }

    public static double clamp(double value) {
        if (!Double.isFinite(value)) {
            return 1.0;
        }
        return Math.max(FLOOR, Math.min(CEILING, value));
    }

    private static String normalise(String key) {
        return key.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
