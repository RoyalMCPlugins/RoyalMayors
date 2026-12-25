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
            com.mystipixel.royalcommon.util.Startup.fail(this, "Could not read or write the server id file", e)
            return
        }
        val db = try {
            Database.open(dataFolder, storage, logger)
        } catch (e: SQLException) {
            com.mystipixel.royalcommon.util.Startup.fail(this, "Could not open the database", e)
            return
        }
        this.database = db
        val executor = DbExecutor("RoyalMayors", MainThread.bukkit(this), logger)
        this.dbExecutor = executor
        val electionService = try {
            ElectionService(Store(db), executor, serverId, logger, { settings() }, { content }, ::isInstalled)
        } catch (e: SQLException) {
            database?.close()
            database = null
            com.mystipixel.royalcommon.util.Startup.fail(this, "Could not prepare the election tables", e)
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
            refreshInstalled()
            PerkLayer.compile(this, content, ::isInstalled)
            controller.start()
        })
        logger.info("RoyalMayors enabled with ${content.candidates().size} candidates and ${content.perks().size} perks.")
    }

    // eco cancels all of the plugin's tasks on every reload, including the one at the end of startup, and then
    // calls this; repeating tasks must be started here or they stop for good
    override fun createTasks() {
        val controller = controller ?: return
        server.scheduler.runTaskTimer(this, Runnable {
            val before = installed
            refreshInstalled()
            // a plugin or eco extension that came or went changes which perks can run
            if (installed != before && this.controller != null) {
                PerkLayer.compile(this, content, ::isInstalled)
            }
        }, 100L, 100L)
        controller.startPolling()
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
            PerkLayer.compile(this, content, ::isInstalled)
            controller?.pollSoon()
        }
    }

    private fun loadFiles() {
        refreshInstalled()
        val file = File(dataFolder, "config.yml")
        val yaml = YamlConfiguration()
        try {
            yaml.load(file)
            settings = Settings(yaml, logger)
            PerkLayer.zone = settings!!.calendar.zone()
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
        content.load(dataFolder, ::isInstalled)
        eligibility.load(settings())
        loadKey()
    }

    // Names of installed plugins and loaded eco extensions, lower case. Built on the main thread (extensions can
    // be reloaded there) and read from the database thread when a ballot is drawn.
    @Volatile
    private var installed: Set<String> = emptySet()

    /** Main thread: lists installed plugins and eco extensions such as RoyalGarden, which has no plugin.yml. */
    fun refreshInstalled() {
        val names = HashSet<String>()
        for (plugin in server.pluginManager.plugins) {
            names += plugin.name.lowercase()
            try {
                if (plugin is com.willfp.eco.core.EcoPlugin && plugin.isEnabled && plugin.isSupportingExtensions) {
                    plugin.extensionLoader.loadedExtensions.forEach { names += it.name.lowercase() }
                }
            } catch (e: Exception) {
                // keep what we have for this plugin; the next refresh tries again
            } catch (e: LinkageError) {
            }
        }
        installed = names
    }

    /**
     * Whether a plugin or an eco extension is installed. Extensions only show up once their host plugin has
     * enabled, which for RoyalSkyblock is after RoyalMayors.
     */
    fun isInstalled(name: String): Boolean = name.lowercase() in installed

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
        // perks added in a later version are copied once; a file the owner deleted afterwards stays deleted.
        // They do nothing until a candidate lists them.
        for (path in if (File(dataFolder, "perks").isDirectory) ADDED_PERKS else emptyList()) {
            val key = "added:$path"
            if (key in noted) {
                continue
            }
            val file = File(dataFolder, path)
            if (!file.exists() && getResource(path) != null) {
                try {
                    saveResource(path, false)
                } catch (e: Exception) {
                    // checked below
                }
                if (!file.isFile) {
                    continue // try again next start
                }
                logger.info("Added the new perk file $path. Add its id to a candidate's perks to use it.")
            }
            noted.add(key)
            notedChanged = true
        }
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
                    logger.warning("Could not update $path (${e.message}). ${fix.reason} ${fix.hint ?: ""}")
                }
            } else if (fix.hint != null && noteKey(path, fix) !in noted && !fix.markers.all { text.contains(it) }) {
                logger.warning("$path was edited, so it was not updated. ${fix.reason} ${fix.hint} "
                        + "This warning is shown once.")
                noted.add(noteKey(path, fix))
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

    // hint is null for an improvement: an edited copy is then left alone without a warning
    private class PerkFix(
        val oldHashes: Set<String>,
        val reason: String,
        val hint: String? = null,
        /** text an edited copy contains once the owner has applied the hint, so the warning is skipped */
        val markers: List<String> = listOf("player_placed"),
    )

    private companion object {
        /** Perk files added after the first release, copied once onto servers that already have a perks folder. */
        val ADDED_PERKS = listOf("perks/contest_season.yml", "perks/prize_pool.yml")

        // SHA-256 of each file as 2026.50.0 wrote it
        val FIXED_PERKS = mapOf(
            // 2026.50.0 copies get both fixes; 2026.52.0 copies (second hash) only lack fractional
            "perks/jesters_luck.yml" to PerkFix(
                setOf("a560f1b2dfecc84180524e7e1bcac01ded0d6fe5ec697a043ba59638c7abcc58",
                    "198b46a6fbb9a5155aa28eb387b9a2e6a772b0879c2293351be47e4e9e6d7182"),
                "Jester's Luck multiplied drops from blocks players placed, which copied items, and its bonus was "
                        + "rounded up to double.",
                "Add `player_placed: false` under its filters, and leave out blocks that can fall (sand, gravel, "
                        + "anvils, concrete powder) and two-block blocks (doors, beds, tall flowers). Add "
                        + "`fractional: true` under its args.",
                markers = listOf("player_placed", "fractional"),
            ),
            "perks/prospect.yml" to PerkFix(
                setOf("a3d3b199681e146a93f051e724c257e267daa41e06d16f040430ba2a0d8cdb2c",
                    "851037e884558b36b6d72cd8021f7401336822b390e8da3b6233649cf1a37fd1"),
                "Prospector multiplied drops from ores players placed, which copied items, and its bonus was "
                        + "rounded away.",
                "Add `player_placed: false` under its filters and `fractional: true` under its args.",
                markers = listOf("player_placed", "fractional"),
            ),
            "perks/harvest_season.yml" to PerkFix(
                setOf("438a6e8a41687a945e5bf1828ee5866c76f6602ea9a84c1f8a1987190101878a",
                    "74ee6985e2db29281d6b55b46ad0af10faf5711b2fca22b7c11fb84fcc85d5df"),
                "Harvest Season multiplied placed melons, pumpkins and sugar cane, which copied items, and its "
                        + "bonus was rounded away.",
                "Move melon, pumpkin and sugar_cane into a second effect with `player_placed: false`. Don't add it "
                        + "to the crops: planted crops count as placed, so that would turn their bonus off. Add "
                        + "`fractional: true` under each multiply_drops args.",
                markers = listOf("player_placed", "fractional"),
            ),
            "perks/bounty.yml" to PerkFix(
                setOf("d15d77d2937c36312c253c954f8827da1d7805a8d2282830a149f029d5fe3419"),
                "Bounty's bonus was rounded to a whole number, so it gave nothing.",
                "Add `fractional: true` under each multiply_drops args.",
                markers = listOf("fractional"),
            ),
            "perks/wild_card.yml" to PerkFix(
                setOf("402a269009595cad315fb4ed4f3e980b285161a3441c212bdc553bdc8e6e1e32"),
                "Wild Card now gives a different bonus each day instead of double experience all term.",
                markers = listOf("daily"),
            ),
            "perks/high_interest.yml" to PerkFix(
                setOf("ee14c2e81387ac9bf0343489f0db89da6d4d33b73c163df6e7efcddc41b02b1a"),
                "It is no longer drawn on servers without a bank."
            ),
            "perks/thrift.yml" to PerkFix(
                setOf("afdc159f0039dee699a5c7f96a4ff379ac41968cebbdaea2f925b798101b3741"),
                "It is no longer drawn on servers without RoyalAuctions or RoyalBazaar."
            ),
            "perks/tycoons_deal.yml" to PerkFix(
                setOf("418ac96a176ad1eecea8981347bd481e69829533cf85981ba1f7d05a65cbb717"),
                "It is no longer drawn on servers without a market or bank to discount."
            ),
            "perks/tireless.yml" to PerkFix(
                setOf("f84a698fa4ae4f1e1b364716c003d5da570d848ee0cad40084671755a9c7c401"),
                "It is no longer drawn on servers where RoyalHunger stops hunger."
            ),
            "perks/topsy_turvy.yml" to PerkFix(
                setOf("5169523ddc3f424ec1724b7f2c0149db14bc12d24951192c83c968a5616bf356"),
                "It is no longer drawn on servers where RoyalHunger stops hunger."
            ),
            "perks/low_fees.yml" to PerkFix(
                setOf("e1fca7a7a67022ae3ba64ce5ce0c752095a46cb32a35cd3d227acf25be5ad5b9"),
                "It now also lowers the auction sales tax, when that tax is turned on."
            ),
        )

        // the first fixes were noted by path alone; keep reading those, and note later fixes with their marker
        private fun noteKey(path: String, fix: PerkFix) =
            if (fix.markers == listOf("player_placed")) path else path + "#" + fix.markers.joinToString("+")

        fun sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
