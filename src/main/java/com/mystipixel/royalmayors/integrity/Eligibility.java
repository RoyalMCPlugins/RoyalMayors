package com.mystipixel.royalmayors.integrity;

import com.mystipixel.royalmayors.config.Settings;
import com.mystipixel.royalmayors.hooks.EconGuardBridge;
import com.willfp.eco.util.StringUtils;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * The checks that need the live player, run on the main thread before a ballot goes to the database.
 * Account age and "seen before the election opened" are checked inside the cast itself, from the
 * plugin's own table, so they agree across every server of a network.
 */
public final class Eligibility {

    /** Why a player may not cast a ballot, as a lang key, with an optional detail. */
    public record Refusal(String langKey, String detail) {
    }

    private final EconGuardBridge econGuard;
    private final Logger logger;
    private List<Requirement> requirements = List.of();

    public Eligibility(EconGuardBridge econGuard, Logger logger) {
        this.econGuard = econGuard;
        this.logger = logger;
    }

    public void load(Settings settings) {
        List<Requirement> parsed = new ArrayList<>();
        for (String raw : settings.requirements) {
            Requirement requirement = Requirement.parse(raw);
            if (requirement == null) {
                logger.warning("eligibility.requirements: '" + raw + "' is not 'value op number'; ignored.");
            } else {
                parsed.add(requirement);
            }
        }
        this.requirements = List.copyOf(parsed);
    }

    public Refusal check(Player player, Settings settings) {
        if (player.hasPermission("royalmayors.bypass.eligibility")) {
            return null;
        }
        long playedSeconds = player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L;
        if (playedSeconds < settings.minPlaytime.toSeconds()) {
            return new Refusal("not-eligible-playtime", com.mystipixel.royalmayors.util.Durations.format(
                    settings.minPlaytime.minusSeconds(playedSeconds)));
        }
        if (settings.refuseYoung && econGuard.isYoung(player.getUniqueId())) {
            return new Refusal("not-eligible-young", "");
        }
        if (settings.refuseFlagged && econGuard.isFlagged(player.getUniqueId())) {
            return new Refusal("not-eligible-flagged", "");
        }
        for (Requirement requirement : requirements) {
            String left = plain(requirement.left(), player);
            String right = plain(requirement.right(), player);
            if (!requirement.test(left, right)) {
                return new Refusal("not-eligible-requirement", requirement.raw());
            }
        }
        return null;
    }

    /** Accounts that count as the same person for {@code ballots-per-person}; empty when that is off. */
    public CompletableFuture<Set<UUID>> samePerson(Player player, Settings settings) {
        if (settings.ballotsPerPerson <= 0 || player.hasPermission("royalmayors.bypass.eligibility")) {
            return CompletableFuture.completedFuture(Set.of());
        }
        return econGuard.linkedAccounts(player.getUniqueId());
    }

    @SuppressWarnings("deprecation")
    private static String plain(String text, Player player) {
        String formatted = org.bukkit.ChatColor.stripColor(StringUtils.format(text, player));
        return formatted == null ? "" : formatted;
    }
}
