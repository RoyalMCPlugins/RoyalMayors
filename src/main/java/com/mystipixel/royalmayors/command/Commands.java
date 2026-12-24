package com.mystipixel.royalmayors.command;

import com.mystipixel.royalmayors.MayorController;
import com.mystipixel.royalmayors.RoyalMayorsPlugin;
import com.mystipixel.royalmayors.config.Candidate;
import com.mystipixel.royalmayors.config.Content;
import com.mystipixel.royalmayors.config.Perk;
import com.mystipixel.royalmayors.config.Settings;
import com.mystipixel.royalmayors.election.DrawnCandidate;
import com.mystipixel.royalmayors.election.Office;
import com.mystipixel.royalmayors.election.Snapshot;
import com.mystipixel.royalmayors.modifier.ModifierRegistry;
import com.mystipixel.royalmayors.util.Durations;
import com.mystipixel.royalmayors.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;

/** /mayor, /election and /mayoradmin. */
public final class Commands implements TabExecutor {

    private static final List<String> ADMIN = List.of("status", "start", "end", "skip", "reroll", "pause", "resume",
            "setmayor", "void", "audit", "log", "modifiers", "preview", "reload");

    private final RoyalMayorsPlugin plugin;

    public Commands(RoyalMayorsPlugin plugin) {
        this.plugin = plugin;
    }

    private Messages lang() {
        return plugin.messages();
    }

    private MayorController controller() {
        return plugin.controller();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("mayoradmin")) {
            admin(sender, args);
            return true;
        }
        if (!(sender instanceof Player player)) {
            lang().send(sender, "players-only");
            return true;
        }
        if (!player.hasPermission("royalmayors.use")) {
            lang().send(player, "no-permission");
            return true;
        }
        if (controller() == null) {
            lang().send(player, "not-ready");
            return true;
        }
        if (name.equals("election")) {
            plugin.menus().openElection(player);
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "history" -> plugin.menus().openHistory(player);
            case "perks" -> plugin.menus().openPerks(player);
            case "election", "ballot" -> plugin.menus().openElection(player);
            default -> plugin.menus().openMain(player);
        }
        return true;
    }

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("royalmayors.admin")) {
            lang().send(sender, "no-permission");
            return;
        }
        if (args.length == 0) {
            lang().send(sender, "admin-help");
            return;
        }
        String actor = sender.getName();
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            plugin.reloadAll();
            lang().send(sender, "reloaded");
            return;
        }
        if (controller() == null) {
            lang().send(sender, "not-ready");
            return;
        }
        switch (sub) {
            case "status" -> status(sender);
            case "start" -> {
                Duration length = args.length > 1 ? Durations.parse(args[1], null) : null;
                if (args.length > 1 && length == null) {
                    lang().send(sender, "admin-bad-length", "value", args[1]);
                    return;
                }
                reply(sender, controller().service().startNow(actor, length), "admin-start-");
            }
            case "end" -> reply(sender, controller().service().forceEnd(actor), "admin-end-");
            case "skip" -> reply(sender, controller().service().skip(actor), "admin-skip-");
            case "pause" -> reply(sender, controller().service().pause(actor, true), "admin-");
            case "resume" -> reply(sender, controller().service().pause(actor, false), "admin-");
            case "reroll" -> after(sender, controller().service().reroll(actor), (result, error) -> {
                if (error != null) {
                    lang().send(sender, "admin-error", "error", String.valueOf(error.getMessage()));
                } else if (result.equals("no-election") || result.equals("not-enough")) {
                    lang().send(sender, "admin-reroll-" + result);
                } else {
                    lang().send(sender, "admin-reroll-ok", "voided", result);
                    controller().forgetBallots();
                    if (!result.equals("0")) {
                        for (Player p : Bukkit.getOnlinePlayers()) {
                            lang().send(p, "announce-reroll");
                        }
                    }
                    controller().pollSoon();
                }
            });
            case "setmayor" -> {
                if (args.length < 2) {
                    lang().send(sender, "admin-help");
                    return;
                }
                String mayor = args[1].toLowerCase(Locale.ROOT);
                String minister = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : null;
                reply(sender, controller().service().setMayor(actor, mayor, minister), "admin-setmayor-");
            }
            case "void" -> {
                if (args.length < 2) {
                    lang().send(sender, "admin-help");
                    return;
                }
                UUID target = resolve(args[1]);
                if (target == null) {
                    lang().send(sender, "admin-unknown-player", "player", args[1]);
                    return;
                }
                reply(sender, controller().service().voidBallot(actor, target), "admin-void-");
            }
            case "audit" -> audit(sender, args);
            case "log" -> after(sender, controller().service().auditLines(15), (lines, error) -> {
                if (lines != null) {
                    for (String line : lines) {
                        sender.sendMessage(line);
                    }
                }
            });
            case "modifiers" -> modifiers(sender, args);
            case "preview" -> preview(sender);
            default -> lang().send(sender, "admin-help");
        }
    }

    private void status(CommandSender sender) {
        Snapshot snap = controller().snapshot();
        Office office = Office.current();
        lang().send(sender, "admin-status-term", "mayor", controller().name(office.mayor()),
                "minister", office.minister() == null ? lang().raw("none") : controller().name(office.minister()),
                "perks", String.join(", ", office.allPerks()), "source", office.source());
        if (snap.election() != null) {
            lang().send(sender, "admin-status-election", "number", Integer.toString(snap.election().number()),
                    "status", snap.election().status(),
                    "time", Durations.format(Duration.ofMillis(Math.max(0, snap.election().closesAt() - snap.now()))),
                    "ballots", Integer.toString(snap.totalBallots()));
            for (DrawnCandidate d : snap.candidates()) {
                sender.sendMessage(Messages.color("  &7" + (d.slot() + 1) + ". &f" + d.candidateId()
                        + (d.special() ? " &d(special)" : "") + " &7" + snap.counts().getOrDefault(d.candidateId(), 0)
                        + " &8perks " + String.join(",", d.perks())
                        + (d.ministerPerk() == null ? "" : " &8minister " + d.ministerPerk())));
            }
        }
        if (snap.nextOpensAt() > 0) {
            lang().send(sender, "admin-status-next", "time",
                    Durations.format(Duration.ofMillis(Math.max(0, snap.nextOpensAt() - snap.now()))));
        }
        if (snap.paused()) {
            lang().send(sender, "admin-status-paused");
        }
    }

    /**
     * Who could stand in the next election and with which perks, and the reason anything is left out, from the
     * files and plugins as they are now. Perks a candidate holds are drawn from these pools when the ballot opens.
     */
    private void preview(CommandSender sender) {
        Content content = plugin.content();
        Settings s = plugin.settings();
        java.util.function.Predicate<String> present = plugin::isInstalled;
        java.util.Set<String> inOffice = new java.util.HashSet<>();
        Office office = Office.current();
        if (office.mayor() != null) {
            inOffice.add(office.mayor());
        }
        if (office.minister() != null) {
            inOffice.add(office.minister());
        }
        int regulars = 0;
        sender.sendMessage(Messages.color("&eNext election preview &7(ballot of " + s.draw.ballotSize()
                + ", needs at least " + s.draw.minCandidates() + ")"));
        for (Candidate c : content.candidates().values()) {
            List<String> usable = new ArrayList<>();
            List<String> left = new ArrayList<>();
            for (String id : c.perks()) {
                Perk p = content.perk(id);
                String why = p == null ? "no perks/" + id + ".yml" : perkProblem(p, present);
                if (why == null) {
                    usable.add(id);
                } else {
                    left.add(id + " &8(" + why + ")");
                }
            }
            String reason = null;
            if (!Content.available(c.requiresPlugins(), present)) {
                reason = "needs " + String.join(", ", missing(c.requiresPlugins(), present));
            } else if (usable.isEmpty()) {
                reason = "no usable perks";
            } else if (inOffice.contains(c.id())) {
                reason = "in office, sits this one out";
            } else if (c.special() && !s.draw.specialRotation().contains(c.id())) {
                reason = "special, not in ballot.specials.rotation";
            }
            if (reason == null && !c.special()) {
                regulars++;
            }
            sender.sendMessage(Messages.color("  " + (reason == null ? "&a" : "&c") + c.id()
                    + (c.special() ? " &d(special)" : "") + (reason == null ? "" : " &7- " + reason)));
            if (!usable.isEmpty()) {
                sender.sendMessage(Messages.color("    &7perks: &f" + String.join(", ", usable)));
            }
            if (!left.isEmpty()) {
                sender.sendMessage(Messages.color("    &7left out: &c" + String.join("&7, &c", left)));
            }
        }
        sender.sendMessage(Messages.color((regulars >= s.draw.minCandidates() ? "&a" : "&c") + regulars
                + " regular candidate(s) can stand"
                + (regulars >= s.draw.minCandidates() ? "." : ": too few, no election would open.")));
    }

    private static String perkProblem(Perk p, java.util.function.Predicate<String> present) {
        List<String> need = missing(p.requiresPlugins(), present);
        if (!need.isEmpty()) {
            return "needs " + String.join(", ", need);
        }
        if (!p.requiresAnyPlugins().isEmpty() && p.requiresAnyPlugins().stream().noneMatch(present)) {
            return "needs one of " + String.join(", ", p.requiresAnyPlugins());
        }
        List<String> clash = p.conflictsPlugins().stream().filter(present).toList();
        return clash.isEmpty() ? null : "off with " + String.join(", ", clash);
    }

    private static List<String> missing(List<String> plugins, java.util.function.Predicate<String> present) {
        return plugins.stream().filter(name -> !present.test(name)).toList();
    }

    private void audit(CommandSender sender, String[] args) {
        if (!sender.hasPermission("royalmayors.admin.audit")) {
            lang().send(sender, "no-permission");
            return;
        }
        Snapshot snap = controller().snapshot();
        if (snap.election() == null) {
            lang().send(sender, "admin-end-no-election");
            return;
        }
        long id = snap.election().id();
        if (args.length > 1) {
            after(sender, controller().service().ballotsOnAddress(id, args[1]), (rows, error) -> {
                if (rows == null || rows.isEmpty()) {
                    lang().send(sender, "admin-audit-none");
                    return;
                }
                for (String[] row : rows) {
                    OfflinePlayer p = Bukkit.getOfflinePlayer(UUID.fromString(row[0]));
                    sender.sendMessage(Messages.color("  &f" + (p.getName() == null ? row[0] : p.getName()) + " &7-> &f" + row[1]));
                }
            });
            return;
        }
        after(sender, controller().service().addressGroups(id), (rows, error) -> {
            if (rows == null || rows.isEmpty()) {
                lang().send(sender, "admin-audit-none");
                return;
            }
            lang().send(sender, "admin-audit-header");
            for (String[] row : rows) {
                sender.sendMessage(Messages.color("  &f" + row[0].substring(0, 12) + " &7" + row[1] + " ballots"));
            }
        });
    }

    private void modifiers(CommandSender sender, String[] args) {
        lang().send(sender, "admin-modifiers-server", "values", ModifierRegistry.serverValues().toString());
        Player target = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : (sender instanceof Player p ? p : null);
        if (target != null) {
            List<String> parts = new ArrayList<>();
            for (String key : List.of("auction_fee", "auction_tax", "bazaar_spread", "bank_interest", "upgrade_cost",
                    "garden_visitor_timer", "garden_pest_rate")) {
                parts.add(key + "=" + ModifierRegistry.multiplier(target.getUniqueId(), key));
            }
            lang().send(sender, "admin-modifiers-player", "player", target.getName(), "values", String.join(", ", parts));
        }
    }

    private void reply(CommandSender sender, CompletableFuture<String> future, String prefix) {
        after(sender, future, (result, error) -> {
            if (error != null) {
                plugin.getLogger().warning("Admin command failed: " + error);
                lang().send(sender, "admin-error", "error", String.valueOf(error.getMessage()));
                return;
            }
            lang().send(sender, prefix + result);
            controller().pollSoon();
        });
    }

    /**
     * Runs {@code then} on the main thread once {@code future} is done. RCON reads the reply only while the
     * command runs, so for an RCON sender the database answer is awaited (a few seconds at most) instead.
     */
    private <T> void after(CommandSender sender, CompletableFuture<T> future, BiConsumer<T, Throwable> then) {
        if (sender instanceof RemoteConsoleCommandSender) {
            T value = null;
            Throwable error = null;
            try {
                value = future.get(5, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                error = e.getCause();
            } catch (TimeoutException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                // still running: answer later in the log, and tell the RCON client now
                future.whenComplete((r, err) -> sync(() -> then.accept(r, err)));
                sender.sendMessage("Still working; the result will be in the server log.");
                return;
            }
            then.accept(value, error);
            return;
        }
        future.whenComplete((r, err) -> sync(() -> then.accept(r, err)));
    }

    private void sync(Runnable task) {
        Bukkit.getScheduler().runTask(plugin, task);
    }

    @SuppressWarnings("deprecation")
    private static UUID resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online.getUniqueId();
        }
        try {
            return UUID.fromString(name);
        } catch (IllegalArgumentException ignored) {
            OfflinePlayer offline = Bukkit.getOfflinePlayerIfCached(name);
            return offline == null ? null : offline.getUniqueId();
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        List<String> options = new ArrayList<>();
        if (name.equals("mayor") && args.length == 1) {
            options.addAll(List.of("history", "perks", "election"));
        } else if (name.equals("mayoradmin") && sender.hasPermission("royalmayors.admin")) {
            if (args.length == 1) {
                options.addAll(ADMIN);
            } else if (args[0].equalsIgnoreCase("setmayor") && (args.length == 2 || args.length == 3)) {
                for (Candidate c : plugin.content().candidates().values()) {
                    options.add(c.id());
                }
            } else if (args[0].equalsIgnoreCase("start") && args.length == 2) {
                options.addAll(List.of("10m", "1h", "1d"));
            } else if ((args[0].equalsIgnoreCase("void") || args[0].equalsIgnoreCase("modifiers")) && args.length == 2) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    options.add(p.getName());
                }
            }
        }
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(last));
        return options;
    }
}
