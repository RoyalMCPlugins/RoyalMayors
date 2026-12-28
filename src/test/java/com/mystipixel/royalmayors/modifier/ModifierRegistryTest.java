package com.mystipixel.royalmayors.modifier;

import com.mystipixel.royalmayors.api.RoyalModifiers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModifierRegistryTest {

    @AfterEach
    void clear() {
        ModifierRegistry.clearPlayers();
        ModifierRegistry.setServer(Map.of());
    }

    @Test
    void productPerKeyAndNeutralDefault() {
        UUID p = UUID.randomUUID();
        ModifierRegistry.put(p, UUID.randomUUID(), "auction_fee", 0.5);
        ModifierRegistry.put(p, UUID.randomUUID(), "Auction_Fee", 0.8);
        ModifierRegistry.put(p, UUID.randomUUID(), "bank_interest", 1.25);
        assertEquals(0.4, RoyalModifiers.multiplier(p, "auction_fee"), 1e-9);
        assertEquals(1.0, RoyalModifiers.multiplier(p, "bazaar_spread"));
        assertEquals(1.0, RoyalModifiers.multiplier(UUID.randomUUID(), "auction_fee"));
        assertEquals(1.0, RoyalModifiers.multiplier(null, null));
    }

    @Test
    void neverReachesZeroAndRemovalWorks() {
        UUID p = UUID.randomUUID();
        UUID instance = UUID.randomUUID();
        ModifierRegistry.put(p, instance, "bazaar_spread", 0.0);
        assertEquals(ModifierRegistry.FLOOR, RoyalModifiers.multiplier(p, "bazaar_spread"));
        ModifierRegistry.remove(p, instance);
        assertEquals(1.0, RoyalModifiers.multiplier(p, "bazaar_spread"));
    }

    @Test
    void serverValues() {
        ModifierRegistry.setServer(Map.of("bank_interest", 1.5));
        assertEquals(1.5, RoyalModifiers.serverMultiplier("bank_interest"));
        assertEquals(1.0, RoyalModifiers.serverMultiplier("upgrade_cost"));
        ModifierRegistry.setServer(Map.of("x", 1000.0));
        assertEquals(ModifierRegistry.CEILING, RoyalModifiers.serverMultiplier("x"));
    }

    @Test
    void theAdminListNamesEveryServerWideKey() {
        ModifierRegistry.setServer(Map.of("contest_medals", 2.0, "custom_key", 0.5));
        String text = ModifierRegistry.describeServer();
        assertTrue(text.contains("contest_medals=2.0"), text);
        assertTrue(text.contains("contest_frequency=1.0"), text);
        assertTrue(text.contains("contest_brackets=1.0"), text);
        assertTrue(text.contains("auction_fee=1.0"), text);
        assertTrue(text.endsWith("custom_key=0.5"), text);
        // the contest keys have no value for one player, so they are not shown for one
        assertFalse(ModifierRegistry.describe(UUID.randomUUID()).contains("contest_"));
    }
}
