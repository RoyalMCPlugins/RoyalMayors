package com.mystipixel.royalmayors.config;

import com.mystipixel.royalmayors.election.BallotDraw;
import com.mystipixel.royalmayors.election.Calendar;
import com.mystipixel.royalmayors.util.Durations;
import org.bukkit.configuration.ConfigurationSection;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/** config.yml, read once per load. Bad values fall back to the defaults with a warning. */
public final class Settings {

    public enum Results { PERCENT, COUNTS, HIDDEN }

    public enum IpCheck { AUTO, ON, OFF }

    public final Calendar calendar;
    public final boolean firstTermByElection;
    public final BallotDraw.Settings draw;
    public final boolean allowChange;
    public final Results results;
    public final int hideResultsBelow;
    public final int minBallots;
    public final boolean lowTurnoutRandom;
    public final int keepBallots;

    public final Duration minPlaytime;
    public final Duration minAccountAge;
    public final boolean seenBeforeOpen;
    public final boolean refuseYoung;
    public final boolean refuseFlagged;
    /** Ballots that accounts EconGuard links may cast together; 0 turns it off. */
    public final int ballotsPerPerson;
    public final List<String> requirements;

    public final IpCheck ipCheck;
    public final int maxPerAddress;
    public final int sharedAddressThreshold;
    public final String keyFile;

    public final boolean announceOpen;
    public final boolean announceClose;
    public final List<Duration> reminders;
    public final boolean joinReminder;
    /** How long before the close the time-left boss bar shows; zero turns it off. */
    public final Duration bossBar;
    /** Console commands run once per player per election when their first ballot is accepted. */
    public final List<String> ballotRewards;
    /** How long after a close a player who missed the result is told on join; zero turns it off. */
    public final Duration resultOnJoin;

    public final List<String> menuOpenCommands;

    public Settings(ConfigurationSection c, Logger log) {
        ConfigurationSection cal = section(c, "calendar");
        ZoneId zone;
        try {
            zone = ZoneId.of(cal.getString("time-zone", "UTC"));
        } catch (DateTimeException e) {
            log.warning("calendar.time-zone is not a known zone; using UTC.");
            zone = ZoneId.of("UTC");
        }
        LocalDateTime anchor;
        try {
            anchor = LocalDateTime.parse(cal.getString("anchor", "2027-01-01T18:00"));
        } catch (DateTimeParseException e) {
            log.warning("calendar.anchor must look like 2027-01-01T18:00; using that.");
            anchor = LocalDateTime.parse("2027-01-01T18:00");
        }
        Duration cycle = Durations.parse(cal.getString("cycle-length"), Duration.ofDays(14));
        Duration voting = Durations.parse(cal.getString("election-length"), Duration.ofDays(7));
        if (voting.compareTo(cycle) > 0) {
            log.warning("calendar.election-length is longer than the cycle; voting runs for the whole cycle.");
        }
        Duration firstMin = Durations.parse(cal.getString("first-election-minimum"), Duration.ofDays(2));
        this.calendar = new Calendar(zone, anchor, cycle, voting, firstMin);
        this.firstTermByElection = !"appoint".equalsIgnoreCase(cal.getString("first-term", "election"));

        ConfigurationSection ballot = section(c, "ballot");
        int size = clamp(ballot.getInt("candidates", 5), 2, 9);
        int min = clamp(ballot.getInt("min-candidates", 3), 2, size);
        double growth = Math.max(0, Math.min(1, ballot.getDouble("perk-growth-chance", 0.5)));
        ConfigurationSection specials = section(ballot, "specials");
        int interval = Math.max(0, specials.getInt("every", 4));
        List<String> rotation = new ArrayList<>();
        for (String id : specials.getStringList("rotation")) {
            rotation.add(id.toLowerCase(Locale.ROOT));
        }
        this.draw = new BallotDraw.Settings(size, min, growth, interval, rotation);
        this.allowChange = ballot.getBoolean("allow-change", true);
        this.results = parseEnum(Results.class, ballot.getString("show-results", "percent"), Results.PERCENT, log,
                "ballot.show-results");
        this.hideResultsBelow = Math.max(0, ballot.getInt("hide-results-below", 5));
        this.minBallots = Math.max(0, ballot.getInt("min-ballots", 3));
        this.lowTurnoutRandom = "random".equalsIgnoreCase(ballot.getString("low-turnout", "extend"));
        this.keepBallots = Math.max(1, ballot.getInt("keep-ballots-for", 6));
        this.ballotRewards = List.copyOf(ballot.getStringList("rewards"));

        ConfigurationSection el = section(c, "eligibility");
        this.minPlaytime = Durations.parseOrZero(el.getString("min-playtime"), Duration.ofHours(2));
        this.minAccountAge = Durations.parseOrZero(el.getString("min-account-age"), Duration.ofDays(1));
        this.seenBeforeOpen = el.getBoolean("seen-before-election-opened", true);
        this.refuseYoung = el.getBoolean("econguard.refuse-young", true);
        this.refuseFlagged = el.getBoolean("econguard.refuse-flagged", false);
        this.ballotsPerPerson = Math.max(0, el.getInt("econguard.ballots-per-person", 0));
        this.requirements = el.getStringList("requirements");

        ConfigurationSection ip = section(c, "address-check");
        // YAML reads an unquoted on/off as true/false
        String mode = ip.getString("mode", "auto");
        mode = "true".equalsIgnoreCase(mode) ? "on" : "false".equalsIgnoreCase(mode) ? "off" : mode;
        this.ipCheck = parseEnum(IpCheck.class, mode, IpCheck.AUTO, log, "address-check.mode");
        this.maxPerAddress = Math.max(1, ip.getInt("max-ballots-per-address", 2));
        this.sharedAddressThreshold = Math.max(2, ip.getInt("auto-off-when-shared-by", 8));
        this.keyFile = ip.getString("key-file", "address-key.txt");

        ConfigurationSection an = section(c, "announcements");
        this.announceOpen = an.getBoolean("election-opens", true);
        this.announceClose = an.getBoolean("election-closes", true);
        List<Duration> rem = new ArrayList<>();
        for (String text : an.getStringList("reminders")) {
            Duration d = Durations.parse(text, null);
            if (d != null) {
                rem.add(d);
            }
        }
        rem.sort(java.util.Comparator.reverseOrder());
        this.reminders = rem;
        this.joinReminder = an.getBoolean("remind-on-join", true);
        this.bossBar = Durations.parseOrZero(an.getString("boss-bar"), Duration.ofHours(1));
        this.resultOnJoin = Durations.parseOrZero(an.getString("result-on-join"), Duration.ofDays(7));
        this.menuOpenCommands = c == null ? List.of() : c.getStringList("menu.extra-commands");
    }

    private static ConfigurationSection section(ConfigurationSection parent, String path) {
        ConfigurationSection s = parent == null ? null : parent.getConfigurationSection(path);
        return s != null ? s : new org.bukkit.configuration.MemoryConfiguration();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String text, E fallback, Logger log, String path) {
        try {
            return Enum.valueOf(type, text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            log.warning(path + " '" + text + "' is not valid; using " + fallback.name().toLowerCase(Locale.ROOT) + ".");
            return fallback;
        }
    }
}
