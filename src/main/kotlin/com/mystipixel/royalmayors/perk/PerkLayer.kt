package com.mystipixel.royalmayors.perk

import com.mystipixel.royalmayors.config.Content
import com.mystipixel.royalmayors.election.Office
import com.mystipixel.royalmayors.modifier.ModifierRegistry
import com.willfp.eco.core.EcoPlugin
import com.willfp.libreforge.ProvidedHolder
import com.willfp.libreforge.SimpleProvidedHolder
import com.willfp.libreforge.ViolationContext
import com.willfp.libreforge.registerGenericHolderProvider
import com.willfp.libreforge.registerSpecificHolderProvider
import com.willfp.libreforge.toDispatcher
import com.willfp.libreforge.updateHolders
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player

/**
 * Turns the perks of the term in office into libreforge holders.
 *
 * - `effects:` go to every online player (each perk's own `conditions:` still gate it per player).
 * - The minister perk uses its `minister-effects:` when the file has them, else its normal effects.
 * - `minion-effects:` go to every EcoMinions minion, through a second provider (MinionHook).
 *
 * The election core never sees libreforge types: it sets [Office] and calls [refresh].
 */
object PerkLayer {

    // section = the perk file this version was compiled from, so server-wide values match the kept version
    private class Compiled(
        val player: PerkHolder?,
        val minister: PerkHolder?,
        val minion: PerkHolder?,
        val section: org.bukkit.configuration.ConfigurationSection,
        /** `daily:` entries, one of which is active each day in place of `effects:` */
        val daily: List<Daily> = emptyList()
    )

    private class Daily(val holder: PerkHolder?, val section: org.bukkit.configuration.ConfigurationSection)

    /** The calendar's zone: a daily perk switches at midnight there. Set when the config loads. */
    @JvmStatic
    @Volatile
    var zone: java.time.ZoneId = java.time.ZoneOffset.UTC

    private var lastDay = Long.MIN_VALUE

    // Effects that would leave something behind when the term ends.
    private val refusedOnMinions = setOf("minion_capacity")

    @Volatile
    private var compiled: Map<String, Compiled> = emptyMap()

    @Volatile
    private var playerHolders: List<ProvidedHolder> = emptyList()

    @Volatile
    private var minionHolders: List<ProvidedHolder> = emptyList()

    private var registered = false

    @JvmStatic
    fun register(plugin: EcoPlugin) {
        if (registered) {
            return
        }
        registered = true
        registerSpecificHolderProvider<Player> { playerHolders }
        registerGenericHolderProvider { dispatcher ->
            if (MinionHook.isMinion(dispatcher.dispatcher)) minionHolders else emptyList()
        }
    }

    /**
     * Recompiles every perk file. A perk that fails, or loses an effect or condition libreforge could not
     * read, keeps its previous compiled version; with no previous version it runs with what did load.
     *
     * A perk whose plugins are not installed ([com.mystipixel.royalmayors.config.Perk.usable]) is not compiled:
     * its effects come from those plugins and would only fill the log with errors. One line lists them.
     */
    @JvmStatic
    fun compile(plugin: EcoPlugin, content: Content, pluginPresent: (String) -> Boolean) {
        val out = mutableMapOf<String, Compiled>()
        val skipped = mutableListOf<String>()
        for ((id, perk) in content.perks()) {
            if (!perk.usable { pluginPresent(it) }) {
                skipped += "$id (" + needs(perk) + ")"
                continue
            }
            try {
                val section = perk.section()
                val base = "perk $id"
                var incomplete = false
                val mark = { incomplete = true }
                val fresh = Compiled(
                    compilePerkHolder(plugin, NamespacedKey(plugin, "perk_$id"), section, "effects",
                        ViolationContext(plugin, base), incomplete = mark),
                    compilePerkHolder(plugin, NamespacedKey(plugin, "minister_$id"), section, "minister-effects",
                        ViolationContext(plugin, "$base minister"), incomplete = mark),
                    compilePerkHolder(plugin, NamespacedKey(plugin, "minion_$id"), section, "minion-effects",
                        ViolationContext(plugin, "$base minions"), refusedOnMinions, mark),
                    section,
                    compileDaily(plugin, id, section, mark)
                )
                val previous = compiled[id]
                out[id] = if (incomplete && previous != null) previous else fresh
                if (incomplete) {
                    plugin.logger.severe("Perk $id has an effect or condition that did not load (see above); " +
                            if (previous != null) "keeping the last good version." else "it runs without it.")
                }
            } catch (e: Exception) {
                val previous = compiled[id]
                if (previous != null) {
                    out[id] = previous
                }
                plugin.logger.severe("Perk $id did not compile (${e.message}); " +
                        if (previous != null) "keeping the last good version." else "it is skipped.")
            }
        }
        compiled = out
        if (skipped != lastSkipped) {
            lastSkipped = skipped
            if (skipped.isNotEmpty()) {
                plugin.logger.info("Perks left out because a plugin they need is missing: " + skipped.joinToString(", "))
            }
        }
        rebuild(content)
    }

    // the last list logged, so a reload with nothing new stays quiet
    private var lastSkipped: List<String> = emptyList()

    private fun needs(perk: com.mystipixel.royalmayors.config.Perk): String {
        val parts = mutableListOf<String>()
        if (perk.requiresPlugins().isNotEmpty()) parts += "needs " + perk.requiresPlugins().joinToString(", ")
        if (perk.requiresAnyPlugins().isNotEmpty()) parts += "needs one of " + perk.requiresAnyPlugins().joinToString(", ")
        if (perk.conflictsPlugins().isNotEmpty()) parts += "not with " + perk.conflictsPlugins().joinToString(", ")
        return parts.joinToString("; ")
    }

    // each daily entry is compiled with the perk's own conditions, so they still gate it per player
    private fun compileDaily(plugin: EcoPlugin, id: String, section: org.bukkit.configuration.ConfigurationSection,
                             mark: () -> Unit): List<Daily> {
        val days = section.getConfigurationSection("daily") ?: return emptyList()
        val out = mutableListOf<Daily>()
        for ((index, key) in days.getKeys(false).withIndex()) {
            val day = days.getConfigurationSection(key) ?: continue
            val merged = org.bukkit.configuration.MemoryConfiguration()
            merged.set("effects", day.getMapList("effects"))
            merged.set("conditions", section.getMapList("conditions"))
            val holder = compilePerkHolder(plugin, NamespacedKey(plugin, "perk_${id}_day_${index}_" + key.lowercase()
                .replace(Regex("[^a-z0-9_]"), "_")), merged, "effects", ViolationContext(plugin, "perk $id daily $key"),
                incomplete = mark)
            out += Daily(holder, day)
        }
        return out
    }

    private fun today(): Long = java.time.LocalDate.now(zone).toEpochDay()

    /** Today's entry of a daily perk, or null for a perk without `daily:`. */
    private fun todayOf(c: Compiled): Daily? =
        if (c.daily.isEmpty()) null else c.daily[com.mystipixel.royalmayors.util.DailyRotation.index(today(), c.daily.size)]

    /** The description of today's bonus of a daily perk; empty for any other perk. */
    @JvmStatic
    fun todayDescription(perkId: String): List<String> {
        val c = compiled[perkId] ?: return emptyList()
        return todayOf(c)?.section?.getStringList("description") ?: emptyList()
    }

    /** Called every few seconds: rebuilds once when the day changes, so a daily perk switches at midnight. */
    @JvmStatic
    fun checkDay(content: Content) {
        val day = today()
        if (day != lastDay) {
            val first = lastDay == Long.MIN_VALUE
            lastDay = day
            if (!first && compiled.values.any { it.daily.isNotEmpty() }) {
                rebuild(content)
            }
        }
    }

    /** Rebuilds the active holder lists from [Office.current] and refreshes everyone. Main thread. */
    @JvmStatic
    fun rebuild(content: Content) {
        val office = Office.current()
        val players = mutableListOf<ProvidedHolder>()
        val minions = mutableListOf<ProvidedHolder>()
        val server = mutableMapOf<String, Double>()

        lastDay = today()
        for (id in office.mayorPerks) {
            val c = compiled[id] ?: continue
            c.player?.let { players += SimpleProvidedHolder(it) }
            c.minion?.let { minions += SimpleProvidedHolder(it) }
            collectServerModifiers(c.section, "effects", server)
            todayOf(c)?.let { d ->
                d.holder?.let { players += SimpleProvidedHolder(it) }
                collectServerModifiers(d.section, "effects", server)
            }
        }
        office.effectiveMinisterPerk()?.let { id ->
            val c = compiled[id]
            if (c != null) {
                val holder = c.minister ?: c.player
                holder?.let { players += SimpleProvidedHolder(it) }
                c.minion?.let { minions += SimpleProvidedHolder(it) }
                collectServerModifiers(c.section, if (c.minister != null) "minister-effects" else "effects", server)
                // a daily perk as minister without its own minister-effects runs its daily entries too
                if (c.minister == null) {
                    todayOf(c)?.let { d ->
                        d.holder?.let { players += SimpleProvidedHolder(it) }
                        collectServerModifiers(d.section, "effects", server)
                    }
                }
            }
        }
        playerHolders = players
        minionHolders = minions
        ModifierRegistry.setServer(server)
        refreshPlayers()
        MinionHook.refreshAll()
    }

    private val warnedExpressions = HashSet<String>()

    // Server-wide value of each royal_modifier key: the plain number from the file, conditions ignored.
    private fun collectServerModifiers(section: org.bukkit.configuration.ConfigurationSection, path: String,
                                       into: MutableMap<String, Double>) {
        for (raw in section.getMapList(path)) {
            if (raw["id"]?.toString() != "royal_modifier") {
                continue
            }
            val args = raw["args"] as? Map<*, *> ?: continue
            val key = args["key"]?.toString() ?: continue
            val text = args["multiplier"]?.toString() ?: continue
            val value = text.toDoubleOrNull()
            if (value == null) {
                if (warnedExpressions.add("$key=$text")) {
                    Bukkit.getLogger().warning("[RoyalMayors] royal_modifier $key uses '$text'. Expressions work for "
                            + "values read per player, but server-wide values (bank and Skyblock interest, Garden "
                            + "timers) need a plain number, so this perk does nothing there.")
                }
                continue
            }
            into.merge(key, value) { a, b -> a * b }
        }
    }

    @JvmStatic
    fun refreshPlayers() {
        for (player in Bukkit.getOnlinePlayers()) {
            player.toDispatcher().updateHolders()
        }
    }

    @JvmStatic
    fun refresh(player: Player) {
        player.toDispatcher().updateHolders()
    }

    @JvmStatic
    fun activePerkIds(): Set<String> = Office.current().allPerks()

    @JvmStatic
    fun clear() {
        playerHolders = emptyList()
        minionHolders = emptyList()
        ModifierRegistry.setServer(emptyMap())
        ModifierRegistry.clearPlayers()
    }
}
