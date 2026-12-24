package com.mystipixel.royalmayors.config;

import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.function.Predicate;

/**
 * One perk file, {@code perks/<id>.yml}. The effect blocks themselves are compiled by the perk layer from
 * {@link #section()}; this class only carries what the election core and the menus need.
 */
public record Perk(
        String id,
        String name,
        List<String> description,
        List<String> requiresPlugins,
        List<String> requiresAnyPlugins,
        List<String> conflictsPlugins,
        boolean minister,
        List<String> ministerDescription,
        ConfigurationSection section
) {

    public static Perk read(String id, ConfigurationSection section) {
        List<String> description = section.getStringList("description");
        List<String> ministerDescription = section.isList("minister-description")
                ? section.getStringList("minister-description")
                : description;
        return new Perk(
                id,
                section.getString("name", id),
                description,
                section.getStringList("requires-plugins"),
                section.getStringList("requires-any-plugins"),
                section.getStringList("conflicts-plugins"),
                section.getBoolean("minister", true),
                ministerDescription,
                section
        );
    }

    /**
     * Whether the perk does anything here: every plugin in {@code requires-plugins}, at least one in
     * {@code requires-any-plugins} (when it lists any), and none in {@code conflicts-plugins}.
     */
    public boolean usable(Predicate<String> pluginPresent) {
        for (String plugin : requiresPlugins) {
            if (!pluginPresent.test(plugin)) {
                return false;
            }
        }
        if (!requiresAnyPlugins.isEmpty() && requiresAnyPlugins.stream().noneMatch(pluginPresent)) {
            return false;
        }
        return conflictsPlugins.stream().noneMatch(pluginPresent);
    }
}
