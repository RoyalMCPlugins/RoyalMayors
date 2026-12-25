package com.mystipixel.royalmayors.util;

import com.willfp.eco.util.StringUtils;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * messages.yml. A key missing from the server's copy falls back to the bundled default, so an old file
 * keeps working after an update. Colours ({@code &a}, {@code &#rrggbb}) and placeholders go through eco.
 */
public final class Messages {

    private final YamlConfiguration lang;
    private final YamlConfiguration defaults;

    private Messages(YamlConfiguration lang, YamlConfiguration defaults) {
        this.lang = lang;
        this.defaults = defaults;
    }

    public static Messages load(Plugin plugin, Logger logger) {
        YamlConfiguration defaults = new YamlConfiguration();
        try (var in = plugin.getResource("messages.yml")) {
            if (in != null) {
                defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (java.io.IOException ignored) {
            // bundled file always exists; a failure here leaves raw keys
        }
        File file = new File(plugin.getDataFolder(), "messages.yml");
        YamlConfiguration lang = new YamlConfiguration();
        if (file.exists()) {
            try {
                lang.load(file);
            } catch (Exception e) {
                logger.severe("messages.yml has an error, using the bundled messages: " + e.getMessage());
                lang = defaults;
            }
        }
        return new Messages(lang, defaults);
    }

    public String raw(String key) {
        String value = lang.getString(key);
        if (value == null) {
            value = defaults.getString(key, key);
        }
        return value;
    }

    public List<String> rawList(String key) {
        List<String> value = lang.isList(key) ? lang.getStringList(key) : defaults.getStringList(key);
        return value == null ? List.of() : value;
    }

    /** Fills {@code %name%} pairs: {@code fill(text, "mayor", "Finley", "time", "2d")}. */
    public static String fill(String text, String... pairs) {
        String out = text;
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out = out.replace("%" + pairs[i] + "%", pairs[i + 1] == null ? "" : pairs[i + 1]);
        }
        return out;
    }

    public String format(Player player, String key, String... pairs) {
        String text = fill(raw(key), pairs).replace("%prefix%", raw("prefix"));
        return player == null ? StringUtils.format(text) : StringUtils.format(text, player);
    }

    public List<String> formatList(Player player, String key, String... pairs) {
        List<String> out = new ArrayList<>();
        for (String line : rawList(key)) {
            String text = fill(line, pairs);
            out.add(player == null ? StringUtils.format(text) : StringUtils.format(text, player));
        }
        return out;
    }

    public void send(CommandSender to, String key, String... pairs) {
        String raw = raw(key);
        if (raw.isEmpty()) {
            return;
        }
        Player player = to instanceof Player p ? p : null;
        to.sendMessage(StringUtils.toComponent(format(player, key, pairs)));
    }

    /** The text without any colour or format codes, & or §, so a message's own colour applies to it. */
    public static String plain(String text) {
        return org.bukkit.ChatColor.stripColor(color(text));
    }

    public static String color(String text) {
        return StringUtils.format(text);
    }
}
