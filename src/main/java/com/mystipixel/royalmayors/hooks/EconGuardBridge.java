package com.mystipixel.royalmayors.hooks;

import com.mystipixel.royalcommon.hooks.EconGuardReporter;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * EconGuard's account checks, by reflection, so EconGuard stays optional. Without EconGuard, or with a build
 * that lacks a check, the answer is as if the check were off.
 */
public final class EconGuardBridge {

    private static final long ANSWER_SECONDS = 2;

    private final EconGuardReporter guard;
    private final Logger logger;
    private volatile long warnedAt;

    public EconGuardBridge(Logger logger) {
        this.guard = new EconGuardReporter(logger);
        this.logger = logger;
    }

    public boolean isYoung(UUID player) {
        return guard.isYoung(player);
    }

    public boolean isFlagged(UUID player) {
        return guard.isFlagged(player);
    }

    /**
     * The other accounts EconGuard has seen on this player's connection. Always completes normally: with an
     * empty set when EconGuard is missing, too old, not keeping linked accounts, failing or too slow.
     */
    public CompletableFuture<Set<UUID>> linkedAccounts(UUID player) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("EconGuard");
        if (plugin == null || !plugin.isEnabled()) {
            return CompletableFuture.completedFuture(Set.of());
        }
        try {
            Object answer = Class.forName("com.mystipixel.econguard.api.EconGuard", true,
                    plugin.getClass().getClassLoader()).getMethod("linkedAccounts", UUID.class).invoke(null, player);
            return withinTime(answer);
        } catch (ClassNotFoundException | NoSuchMethodException older) {
            return CompletableFuture.completedFuture(Set.of());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            logger.log(Level.WARNING, "EconGuard could not be asked for linked accounts; the ballot goes on without", e);
            return CompletableFuture.completedFuture(Set.of());
        }
    }

    @SuppressWarnings("unchecked")
    private CompletableFuture<Set<UUID>> withinTime(Object answer) {
        // a copy, so the time limit does not end EconGuard's own future
        return ((CompletionStage<Set<UUID>>) answer).toCompletableFuture().copy()
                .orTimeout(ANSWER_SECONDS, TimeUnit.SECONDS)
                .handle((linked, error) -> {
                    // one line per minute at most, not one per ballot
                    long now = System.currentTimeMillis();
                    if (error != null && now - warnedAt > 60_000L) {
                        warnedAt = now;
                        logger.warning("EconGuard did not answer about linked accounts; the ballot goes on without: "
                                + error);
                    }
                    return error != null || linked == null ? Set.<UUID>of() : linked;
                });
    }
}
