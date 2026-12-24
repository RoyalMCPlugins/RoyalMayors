package com.mystipixel.royalmayors

import com.mystipixel.royalcommon.storage.DbExecutor
import com.mystipixel.royalcommon.storage.MainThread
import com.mystipixel.royalcommon.storage.ServerId
import com.mystipixel.royalmayors.command.Commands
import com.mystipixel.royalmayors.config.Content
import com.mystipixel.royalmayors.config.Settings
import com.mystipixel.royalmayors.election.ElectionService
import com.mystipixel.royalmayors.election.Office
import com.mystipixel.royalmayors.gui.Menus
import com.mystipixel.royalmayors.hooks.EconGuardBridge
import com.mystipixel.royalmayors.hooks.MayorsExpansion
import com.mystipixel.royalmayors.hooks.Placeholders
import com.mystipixel.royalmayors.integrity.AddressCheck
import com.mystipixel.royalmayors.integrity.Eligibility
import com.mystipixel.royalmayors.integrity.IpHasher
import com.mystipixel.royalmayors.perk.Elements
import com.mystipixel.royalmayors.perk.MinionHook
import com.mystipixel.royalmayors.perk.PerkLayer
import com.mystipixel.royalmayors.storage.Database
import com.mystipixel.royalmayors.storage.Store
import com.mystipixel.royalmayors.util.Durations
import com.mystipixel.royalmayors.util.Messages
import com.willfp.eco.core.placeholder.PlayerPlaceholder
import com.willfp.libreforge.loader.LibreforgePlugin
import com.willfp.libreforge.loader.configs.ConfigCategory
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.sql.SQLException
import java.time.Duration

/**
 * RoyalMayors entry point. Seasonal elections: players choose a mayor, whose perks apply to everyone
 * for the term. The election core is plain Java; this class and the perk package are the libreforge glue.
 */
class RoyalMayorsPlugin : LibreforgePlugin() {

    @Volatile
    private var settings: Settings? = null
    private val content by lazy { Content(logger) }
    private var messages: Messages? = null
    private var menus: Menus? = null
    private var controller: MayorController? = null
    private var database: Database? = null
    private var dbExecutor: DbExecutor? = null
    private var service: ElectionService? = null
    private val econGuard by lazy { EconGuardBridge(logger) }
    private val eligibility by lazy { Eligibility(econGuard, logger) }
    private val addressCheck by lazy { AddressCheck(logger) }
    private var papiRegistered = false

    override fun loadConfigCategories(): List<ConfigCategory> = emptyList()

    fun settings(): Settings = settings!!
    fun content(): Content = content
    fun messages(): Messages = messages!!
    fun menus(): Menus = menus!!
    fun controller(): MayorController? = controller

    override fun handleEnable() {
        copyDefaults()
        loadFiles()

        // elements first: perk files may use them and are compiled right after
        Elements.register()

        val storage = YamlConfiguration.loadConfiguration(File(dataFolder, "config.yml")).getConfigurationSection("storage")
        val serverId = try {
            ServerId.resolve(storage?.getString("server-id", "") ?: "", dataFolder.toPath())
        } catch (e: IOException) {
            logger.severe("Could not read or write the server id file: ${e.message}. Disabling RoyalMayors.")
            server.pluginManager.disablePlugin(this)
            return
        }
        val db = try {
            Database.open(dataFolder, storage, logger)
        } catch (e: SQLException) {
            logger.severe("Could not open the database: ${e.message}. Disabling RoyalMayors.")
            server.pluginManager.disablePlugin(this)
            return
        }
        this.database = db
        val executor = DbExecutor("RoyalMayors", MainThread.bukkit(this), logger)
        this.dbExecutor = executor
        val electionService = try {
            ElectionService(Store(db), executor, serverId, logger, { settings() }, { content },
                { name -> server.pluginManager.getPlugin(name) != null })
        } catch (e: SQLException) {
            logger.severe("Could not prepare the election tables: ${e.message}. Disabling RoyalMayors.")
            server.pluginManager.disablePlugin(this)
            return
        }
        this.service = electionService

        val menus = Menus(this)
        this.menus = menus
        menus.load()

        val controller = MayorController(this, electionService, executor, eligibility, addressCheck)
        this.controller = controller

        val commands = Commands(this)
        for (name in listOf("mayor", "election", "mayoradmin")) {
            getCommand(name)?.let {
                it.setExecutor(commands)
                it.tabCompleter = commands
            }
        }
        server.pluginManager.registerEvents(controller, this)
        server.pluginManager.registerEvents(menus, this)

        val placeholders = Placeholders(this)
        for (id in Placeholders.IDS) {
            PlayerPlaceholder(this, id) { player -> placeholders.resolve(player, id) ?: "" }.register()
        }
        if (server.pluginManager.isPluginEnabled("PlaceholderAPI")) {
            papiRegistered = MayorsExpansion(this, placeholders).register()
        }

        PerkLayer.register(this)
        // other plugins (EcoMinions) finish enabling after us; hook them a tick later
        server.scheduler.runTask(this, Runnable {
            MinionHook.init(logger)
            PerkLayer.compile(this, content)
            controller.start()
        })
        logger.info("RoyalMayors enabled with ${content.candidates().size} candidates and ${content.perks().size} perks.")
    }

    override fun handleReload() {
        // eco calls this from /<plugin> reload paths; keep it the same as /mayoradmin reload
        if (controller != null) {
            reloadAll()
        }
    }

    /** Re-reads every file. A broken file keeps its last good version. */
    fun reloadAll() {
        loadFiles()
        menus?.load()
        if (controller != null) {
            PerkLayer.compile(this, content)
            controller?.pollSoon()
        }
    }

    private fun loadFiles() {
        val file = File(dataFolder, "config.yml")
        val yaml = YamlConfiguration()
        try {
            yaml.load(file)
            settings = Settings(yaml, logger)
            logger.info("Election reminders: " + settings!!.reminders.joinToString(", ") { Durations.format(it) }
                .ifEmpty { "none" })
        } catch (e: Exception) {
            if (settings == null) {
                logger.severe("config.yml has an error (${e.message}); using the defaults until it is fixed.")
                settings = Settings(YamlConfiguration(), logger)
            } else {
                logger.severe("config.yml has an error (${e.message}); keeping the last good settings.")
            }
        }
        messages = Messages.load(this, logger)
        content.load(dataFolder) { name -> server.pluginManager.getPlugin(name) != null }
        eligibility.load(settings())
        loadKey()
    }

    private fun loadKey() {
        val name = settings().keyFile
        val path: Path = if (File(name).isAbsolute) File(name).toPath() else File(dataFolder, name).toPath()
        try {
            addressCheck.setHasher(IpHasher.fromFile(path))
        } catch (e: Exception) {
            addressCheck.setHasher(null)
            logger.severe("Could not read the address key file $path (${e.message}); the per-address cap is off.")
        }
    }

    // Writes the bundled files the first time. Never overwrites a file the server already has. The sample
    // candidates and perks are only written when their folders do not exist yet, so deleting one sticks.
    private fun copyDefaults() {
        for (path in listOf("config.yml", "messages.yml", "gui.yml")) {
            if (!File(dataFolder, path).exists()) {
                saveResource(path, false)
            }
        }
        val firstRun = !File(dataFolder, "candidates").exists() && !File(dataFolder, "perks").exists()
        if (!firstRun) {
            upgradeBundledPerks()
            return
        }
        val index = getResource("bundled-content.txt") ?: return
        index.bufferedReader().useLines { lines ->
            for (line in lines.map { it.trim() }.filter { it.endsWith(".yml") }) {
                if (getResource(line) != null) {
                    saveResource(line, false)
                }
            }
        }
    }

    // Perk files that shipped with a bug. A copy the owner never edited is replaced with the fixed one (the old
    // copy is kept next to it as .old); an edited copy is left alone and the console says once what to change.
    private fun upgradeBundledPerks() {
        val notedFile = File(dataFolder, "perks/.fixes-noted")
        val noted = if (notedFile.isFile) notedFile.readLines().map { it.trim() }.toMutableSet() else mutableSetOf()
        var notedChanged = false
        for ((path, fix) in FIXED_PERKS) {
            val file = File(dataFolder, path)
            if (!file.isFile) {
                continue
            }
            val text = try {
                file.readText()
            } catch (e: IOException) {
                continue
            }
            if (sha256(text.replace("\r\n", "\n")) in fix.oldHashes) {
                try {
                    file.copyTo(File(dataFolder, "$path.old"), overwrite = true)
                    saveResource(path, true)
                    logger.info("Updated $path: ${fix.reason} Your previous copy is $path.old.")
                } catch (e: Exception) {
                    logger.warning("Could not update $path (${e.message}). ${fix.reason} ${fix.hint}")
                }
            } else if (path !in noted && !text.contains("player_placed")) {
                logger.warning("$path was edited, so it was not updated. ${fix.reason} ${fix.hint} "
                        + "This warning is shown once.")
                noted.add(path)
                notedChanged = true
            }
        }
        if (notedChanged) {
            try {
                notedFile.writeText(noted.joinToString("\n", postfix = "\n"))
            } catch (e: IOException) {
                // only means the warning shows again next start
            }
        }
    }

    override fun handleDisable() {
        controller?.stop()
        PerkLayer.clear()
        Office.set(Office.EMPTY)
        dbExecutor?.let { executor ->
            val report = executor.shutdown(Duration.ofSeconds(10))
            if (!report.drained()) {
                logger.warning("Database work left at shutdown: ${report.leftOver()}")
            }
        }
        // after the queue drained, so a queued tick cannot take the lease again
        service?.releaseLease()
        database?.close()
        if (papiRegistered) {
            try {
                MayorsExpansion(this, Placeholders(this)).unregister()
            } catch (ignored: Exception) {
            }
        }
    }

    private class PerkFix(val oldHashes: Set<String>, val reason: String, val hint: String)

    private companion object {
        // SHA-256 of each file as 2026.50.0 wrote it
        val FIXED_PERKS = mapOf(
            "perks/jesters_luck.yml" to PerkFix(
                setOf("a560f1b2dfecc84180524e7e1bcac01ded0d6fe5ec697a043ba59638c7abcc58"),
                "Jester's Luck multiplied drops from blocks players placed, which copied items.",
                "Add `player_placed: false` under its filters, and leave out blocks that can fall (sand, gravel, "
                        + "anvils, concrete powder) and two-block blocks (doors, beds, tall flowers)."
            ),
            "perks/prospect.yml" to PerkFix(
                setOf("a3d3b199681e146a93f051e724c257e267daa41e06d16f040430ba2a0d8cdb2c"),
                "Prospector multiplied drops from ores players placed, which copied items.",
                "Add `player_placed: false` under its filters."
            ),
            "perks/harvest_season.yml" to PerkFix(
                setOf("438a6e8a41687a945e5bf1828ee5866c76f6602ea9a84c1f8a1987190101878a"),
                "Harvest Season multiplied placed melons, pumpkins and sugar cane, which copied items.",
                "Move melon, pumpkin and sugar_cane into a second effect with `player_placed: false`. Don't add it "
                        + "to the crops: planted crops count as placed, so that would turn their bonus off."
            ),
        )

        fun sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
