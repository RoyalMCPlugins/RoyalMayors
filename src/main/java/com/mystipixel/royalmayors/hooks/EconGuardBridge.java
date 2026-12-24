package com.mystipixel.royalmayors.hooks;

import com.mystipixel.royalcommon.hooks.EconGuardReporter;

import java.util.UUID;
import java.util.logging.Logger;

/**
 * EconGuard's young and flagged account checks, through royal-common's shared reader, so EconGuard stays
 * optional. Without EconGuard, or with a build that lacks a check, the answer is false, as if the check were off.
 */
public final class EconGuardBridge {

    private final EconGuardReporter guard;

    public EconGuardBridge(Logger logger) {
        this.guard = new EconGuardReporter(logger);
    }

    public boolean present() {
        return guard.isPresent();
    }

    public boolean isYoung(UUID player) {
        return guard.isYoung(player);
    }

    public boolean isFlagged(UUID player) {
        return guard.isFlagged(player);
    }
}
