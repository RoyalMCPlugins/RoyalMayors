package com.mystipixel.royalmayors.gui;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.mystipixel.royalmayors.MayorController;
import com.mystipixel.royalmayors.RoyalMayorsPlugin;
import com.mystipixel.royalmayors.config.Candidate;
import com.mystipixel.royalmayors.config.Perk;
import com.mystipixel.royalmayors.perk.PerkLayer;
import com.mystipixel.royalmayors.election.DrawnCandidate;
import com.mystipixel.royalmayors.election.Office;
import com.mystipixel.royalmayors.election.Snapshot;
import com.mystipixel.royalmayors.storage.TermRow;
import com.mystipixel.royalmayors.util.Durations;
import com.mystipixel.royalmayors.util.Messages;
import com.willfp.eco.util.StringUtils;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The /mayor menus: overview, election, active perks and history. Layout (slots, rows, materials) comes
 * from gui.yml; every text comes from messages.yml under {@code menu.}.
 */
public final class Menus implements Listener {

    private final RoyalMayorsPlugin plugin;
    private YamlConfiguration gui = new YamlConfiguration();
    private DateTimeFormatter dates = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    public Menus(RoyalMayorsPlugin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        YamlConfiguration defaults = new YamlConfiguration();
        try (var in = plugin.getResource("gui.yml")) {
            if (in != null) {
                defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (java.io.IOException ignored) {
            // bundled
        }
        YamlConfiguration loaded = new YamlConfiguration();
        File file = new File(plugin.getDataFolder(), "gui.yml");
        try {
            if (file.exists()) {
                loaded.load(file);
            }
        } catch (Exception e) {
            plugin.getLogger().severe("gui.yml has an error, keeping the last good layout: " + e.getMessage());
            return;
        }
        loaded.setDefaults(defaults);
        this.gui = loaded;
        ZoneId zone = plugin.settings().calendar.zone();
        try {
            this.dates = DateTimeFormatter.ofPattern(plugin.messages().raw("date-format")).withZone(zone);
        } catch (IllegalArgumentException e) {
            this.dates = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone);
        }
    }

    private MayorController controller() {
        return plugin.controller();
    }

    private Messages lang() {
        return plugin.messages();
    }

    // ---------------------------------------------------------------- menus

    public void openMain(Player player) {
        controller().loadBallot(player, () -> drawMain(player));
    }

    private void drawMain(Player player) {
        ConfigurationSection c = section("main");
        Snapshot snap = controller().snapshot();
        Menu menu = new Menu("main", c.getInt("rows", 4), title(player, "menu.main.title"));
        Office office = Office.current();

        if (office.mayor() != null) {
            List<String> lore = new ArrayList<>(lang().formatList(player, "menu.main.mayor-lore",
                    "term", termLeft(snap)));
            for (String perk : office.mayorPerks()) {
                lore.addAll(perkLines(player, perk, false));
            }
            menu.set(c.getInt("mayor-slot", 11), head(office.mayor(), lang().format(player, "menu.main.mayor-name",
                    "mayor", controller().name(office.mayor())), lore), p -> openPerks(p));
        } else {
            menu.set(c.getInt("mayor-slot", 11), icon(c, "empty-material", Material.SKELETON_SKULL,
                    lang().format(player, "menu.main.no-mayor"), lang().formatList(player, "menu.main.no-mayor-lore")), null);
        }

        if (office.minister() != null && office.effectiveMinisterPerk() != null) {
            List<String> lore = new ArrayList<>(lang().formatList(player, "menu.main.minister-lore"));
            lore.addAll(perkLines(player, office.ministerPerk(), true));
            menu.set(c.getInt("minister-slot", 15), head(office.minister(), lang().format(player,
                    "menu.main.minister-name", "minister", controller().name(office.minister())), lore), null);
        } else {
            menu.set(c.getInt("minister-slot", 15), icon(c, "empty-material", Material.SKELETON_SKULL,
                    lang().format(player, "menu.main.no-minister"), List.of()), null);
        }

        if (snap.electionOpen()) {
            String mine = controller().myBallot(player.getUniqueId());
            menu.set(c.getInt("election-slot", 13), icon(c, "election-material", Material.WRITABLE_BOOK,
                    lang().format(player, "menu.main.election-open", "number", Integer.toString(snap.election().number())),
                    lang().formatList(player, "menu.main.election-open-lore",
                            "time", Durations.format(Duration.ofMillis(snap.election().closesAt() - snap.now())),
                            "choice", mine != null ? controller().name(mine)
                                    : lang().raw(controller().barred(player.getUniqueId())
                                    ? "menu.main.barred-choice" : "menu.main.no-choice"))),
                    this::openElection);
        } else {
            String when = snap.nextOpensAt() > 0
                    ? Durations.format(Duration.ofMillis(Math.max(0, snap.nextOpensAt() - snap.now())))
                    : lang().raw("unknown");
            menu.set(c.getInt("election-slot", 13), icon(c, "closed-material", Material.BOOK,
                    lang().format(player, snap.paused() ? "menu.main.election-paused" : "menu.main.election-closed"),
                    lang().formatList(player, "menu.main.election-closed-lore", "time", when)), null);
        }

        menu.set(c.getInt("perks-slot", 30), icon(c, "perks-material", Material.NETHER_STAR,
                lang().format(player, "menu.main.perks"), lang().formatList(player, "menu.main.perks-lore")), this::openPerks);
        menu.set(c.getInt("history-slot", 32), icon(c, "history-material", Material.CLOCK,
                lang().format(player, "menu.main.history"), lang().formatList(player, "menu.main.history-lore")),
                this::openHistory);
        menu.set(c.getInt("close-slot", 31), icon(c, "close-material", Material.BARRIER,
                lang().format(player, "menu.close"), List.of()), Player::closeInventory);
        menu.fill(filler(c));
        player.openInventory(menu.getInventory());
    }

    public void openElection(Player player) {
        controller().loadBallot(player, () -> drawElection(player));
    }

    private void drawElection(Player player) {
        Snapshot snap = controller().snapshot();
        if (!snap.electionOpen()) {
            lang().send(player, "election-closed");
            drawMain(player);
            return;
        }
        ConfigurationSection c = section("election");
        Menu menu = new Menu("election", c.getInt("rows", 4), title(player, "menu.election.title",
                "number", Integer.toString(snap.election().number())));
        List<Integer> slots = c.getIntegerList("candidate-slots");
        if (slots.isEmpty()) {
            slots = List.of(11, 12, 13, 14, 15);
        }
        String mine = controller().myBallot(player.getUniqueId());
        List<DrawnCandidate> candidates = snap.candidates();
        for (int i = 0; i < candidates.size() && i < slots.size(); i++) {
            DrawnCandidate d = candidates.get(i);
            Candidate cand = plugin.content().candidate(d.candidateId());
            List<String> lore = new ArrayList<>();
            if (cand != null) {
                for (String line : cand.description()) {
                    lore.add(StringUtils.format(line, player));
                }
            }
            lore.addAll(lang().formatList(player, d.special() ? "menu.election.special-header" : "menu.election.perks-header"));
            for (String perk : d.perks()) {
                lore.addAll(perkLines(player, perk, false));
            }
            if (d.ministerPerk() != null) {
                lore.addAll(lang().formatList(player, "menu.election.minister-header"));
                lore.addAll(perkLines(player, d.ministerPerk(), true));
            }
            lore.addAll(lang().formatList(player, "menu.election.share", "share", controller().share(snap, d.candidateId())));
            boolean chosen = d.candidateId().equals(mine);
            lore.addAll(lang().formatList(player, chosen ? "menu.election.chosen" : "menu.election.click"));
            ItemStack item = head(d.candidateId(), lang().format(player, chosen ? "menu.election.name-chosen" : "menu.election.name",
                    "candidate", controller().name(d.candidateId())), lore);
            if (chosen) {
                ItemMeta meta = item.getItemMeta();
                meta.setEnchantmentGlintOverride(true);
                item.setItemMeta(meta);
            }
            String id = d.candidateId();
            menu.set(slots.get(i), item, p -> controller().cast(p, id, result -> {
                if (p.isOnline() && p.getOpenInventory().getTopInventory().getHolder() instanceof Menu open
                        && open.kind.equals("election")) {
                    drawElection(p);
                }
            }));
        }
        menu.set(c.getInt("info-slot", 4), icon(c, "info-material", Material.PAPER,
                lang().format(player, "menu.election.info"),
                lang().formatList(player, plugin.settings().allowChange ? "menu.election.info-lore"
                                : "menu.election.info-lore-locked",
                        "time", Durations.format(Duration.ofMillis(snap.election().closesAt() - snap.now())),
                        "ballots", snap.totalBallots() < plugin.settings().hideResultsBelow
                                ? lang().raw("results-hidden") : Integer.toString(snap.totalBallots()))), null);
        menu.set(c.getInt("back-slot", 31), icon(c, "back-material", Material.ARROW,
                lang().format(player, "menu.back"), List.of()), this::openMain);
        menu.fill(filler(c));
        player.openInventory(menu.getInventory());
    }

    public void openPerks(Player player) {
        ConfigurationSection c = section("perks");
        Menu menu = new Menu("perks", c.getInt("rows", 4), title(player, "menu.perks.title"));
        Office office = Office.current();
        List<Integer> slots = c.getIntegerList("slots");
        if (slots.isEmpty()) {
            slots = List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25);
        }
        int i = 0;
        List<String[]> active = new ArrayList<>();
        for (String perk : office.mayorPerks()) {
            active.add(new String[]{perk, "mayor"});
        }
        if (office.effectiveMinisterPerk() != null) {
            active.add(new String[]{office.ministerPerk(), "minister"});
        }
        for (String[] entry : active) {
            if (i >= slots.size()) {
                break;
            }
            Perk perk = plugin.content().perk(entry[0]);
            boolean minister = entry[1].equals("minister");
            List<String> lore = new ArrayList<>(perkLines(player, entry[0], minister));
            lore.addAll(lang().formatList(player, minister ? "menu.perks.from-minister" : "menu.perks.from-mayor"));
            Material material = perk == null ? Material.NETHER_STAR
                    : material(perk.section().getString("icon"), Material.NETHER_STAR);
            menu.set(slots.get(i++), item(material, lang().format(player, "menu.perks.name",
                    "perk", controller().perkName(entry[0])), lore), null);
        }
        if (active.isEmpty()) {
            menu.set(c.getInt("empty-slot", 13), icon(c, "empty-material", Material.GLASS_BOTTLE,
                    lang().format(player, "menu.perks.none"), List.of()), null);
        }
        menu.set(c.getInt("back-slot", 31), icon(c, "back-material", Material.ARROW,
                lang().format(player, "menu.back"), List.of()), this::openMain);
        menu.fill(filler(c));
        player.openInventory(menu.getInventory());
    }

    public void openHistory(Player player) {
        ConfigurationSection c = section("history");
        List<Integer> slots = c.getIntegerList("slots");
        if (slots.isEmpty()) {
            slots = List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34);
        }
        final List<Integer> finalSlots = slots;
        controller().service().history(slots.size()).whenComplete((entries, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            Menu menu = new Menu("history", c.getInt("rows", 6), title(player, "menu.history.title"));
            if (entries != null) {
                for (int i = 0; i < entries.size() && i < finalSlots.size(); i++) {
                    TermRow term = entries.get(i).term();
                    Map<String, Integer> results = entries.get(i).results();
                    List<String> lore = new ArrayList<>(lang().formatList(player, "menu.history.lore",
                            "date", dates.format(Instant.ofEpochMilli(term.startedAt())),
                            "minister", term.minister() == null ? lang().raw("none") : controller().name(term.minister()),
                            "source", lang().raw("source." + term.source())));
                    for (String perk : term.perks()) {
                        lore.add(lang().format(player, "menu.history.perk", "perk", controller().perkName(perk)));
                    }
                    if (!results.isEmpty()) {
                        int total = 0;
                        for (int n : results.values()) {
                            total += n;
                        }
                        lore.addAll(lang().formatList(player, "menu.history.results-header",
                                "ballots", Integer.toString(total)));
                        for (Map.Entry<String, Integer> r : results.entrySet()) {
                            lore.add(lang().format(player, r.getKey().equals(term.mayor())
                                            ? "menu.history.result-winner" : "menu.history.result",
                                    // the line's colour marks the winner, so the name's own colour is left out
                                    "candidate", Messages.plain(controller().name(r.getKey())),
                                    "share", controller().share(total, r.getValue())));
                        }
                    }
                    menu.set(finalSlots.get(i), head(term.mayor(), lang().format(player, "menu.history.name",
                            "mayor", controller().name(term.mayor())), lore), null);
                }
            }
            menu.set(c.getInt("back-slot", 49), icon(c, "back-material", Material.ARROW,
                    lang().format(player, "menu.back"), List.of()), this::openMain);
            menu.fill(filler(c));
            player.openInventory(menu.getInventory());
        }));
    }

    // ---------------------------------------------------------------- clicks

    @EventHandler(ignoreCancelled = false)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Consumer<Player> action = menu.action(event.getRawSlot());
        if (action != null) {
            action.accept(player);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) {
            event.setCancelled(true);
        }
    }

    // ---------------------------------------------------------------- items

    private List<String> perkLines(Player player, String perkId, boolean minister) {
        Perk perk = plugin.content().perk(perkId);
        List<String> out = new ArrayList<>();
        out.add(lang().format(player, minister ? "menu.perk-name-minister" : "menu.perk-name",
                "perk", controller().perkName(perkId)));
        if (perk != null) {
            for (String line : minister ? perk.ministerDescription() : perk.description()) {
                out.add(StringUtils.format(lang().raw("menu.perk-line").replace("%line%", line), player));
            }
            // today's bonus only means something for a perk in office, not one on the ballot
            for (String line : PerkLayer.activePerkIds().contains(perkId)
                    ? PerkLayer.todayDescription(perkId) : List.<String>of()) {
                out.add(StringUtils.format(lang().raw("menu.perk-line").replace("%line%", line), player));
            }
        }
        return out;
    }

    private String termLeft(Snapshot snap) {
        if (snap.electionOpen()) {
            return Durations.format(Duration.ofMillis(snap.election().closesAt() - snap.now()));
        }
        if (snap.nextOpensAt() > 0) {
            Duration toOpen = Duration.ofMillis(Math.max(0, snap.nextOpensAt() - snap.now()));
            return Durations.format(toOpen.plus(plugin.settings().calendar.electionLength()));
        }
        return lang().raw("unknown");
    }

    private ConfigurationSection section(String name) {
        ConfigurationSection s = gui.getConfigurationSection(name);
        return s != null ? s : new YamlConfiguration();
    }

    private net.kyori.adventure.text.Component title(Player player, String key, String... pairs) {
        return StringUtils.toComponent(lang().format(player, key, pairs));
    }

    private ItemStack filler(ConfigurationSection c) {
        ItemStack item = new ItemStack(material(c.getString("filler"), Material.GRAY_STAINED_GLASS_PANE));
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(net.kyori.adventure.text.Component.empty());
            meta.setHideTooltip(true);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack icon(ConfigurationSection c, String path, Material fallback, String name, List<String> lore) {
        return item(material(c.getString(path), fallback), name, lore);
    }

    private static Material material(String name, Material fallback) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        Material m = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
        return m == null || !m.isItem() ? fallback : m;
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        decorate(item, name, lore);
        return item;
    }

    private static void decorate(ItemStack item, String name, List<String> lore) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.displayName(StringUtils.toComponent(name).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        List<net.kyori.adventure.text.Component> lines = new ArrayList<>();
        for (String line : lore) {
            lines.add(StringUtils.toComponent(line).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        }
        meta.lore(lines);
        meta.addItemFlags(ItemFlag.values());
        item.setItemMeta(meta);
    }

    private ItemStack head(String candidateId, String name, List<String> lore) {
        Candidate candidate = plugin.content().candidate(candidateId);
        String skin = candidate == null ? "" : candidate.skin();
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        if (skin != null && !skin.isBlank()) {
            try {
                SkullMeta meta = (SkullMeta) item.getItemMeta();
                PlayerProfile profile;
                if (skin.length() > 40) {
                    profile = Bukkit.createProfile(UUID.nameUUIDFromBytes(("royalmayors:" + candidateId)
                            .getBytes(StandardCharsets.UTF_8)), "mayor");
                    profile.setProperty(new ProfileProperty("textures", skin));
                } else {
                    profile = Bukkit.createProfile(skin);
                }
                meta.setPlayerProfile(profile);
                item.setItemMeta(meta);
            } catch (RuntimeException e) {
                // a bad texture string only costs the head its skin
            }
        }
        decorate(item, name, lore);
        return item;
    }
}
