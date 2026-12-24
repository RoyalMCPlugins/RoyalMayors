package com.mystipixel.royalmayors.hooks;

import com.mystipixel.royalmayors.MayorController;
import com.mystipixel.royalmayors.RoyalMayorsPlugin;
import com.mystipixel.royalmayors.config.Candidate;
import com.mystipixel.royalmayors.config.Perk;
import com.mystipixel.royalmayors.election.DrawnCandidate;
import com.mystipixel.royalmayors.election.Office;
import com.mystipixel.royalmayors.election.Snapshot;
import com.mystipixel.royalmayors.util.Durations;
import org.bukkit.OfflinePlayer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Every {@code %royalmayors_<id>%} placeholder. Shared by the eco registration and the PlaceholderAPI
 * expansion. Reads only the in-memory snapshot, so it is cheap to call from scoreboards.
 */
public final class Placeholders {

    public static final List<String> IDS;

    static {
        List<String> ids = new ArrayList<>(List.of("mayor", "mayor_id", "mayor_skin", "minister", "minister_id",
                "minister_skin", "phase", "time_left", "election_number", "ballots", "voted", "choice", "perk_count",
                "last_number", "last_winner", "last_winner_id", "last_minister", "last_ballots"));
        for (int i = 1; i <= 8; i++) {
            ids.add("perk_" + i);
            ids.add("perk_" + i + "_description");
        }
        for (int i = 1; i <= 9; i++) {
            ids.add("candidate_" + i);
            ids.add("candidate_" + i + "_id");
            ids.add("candidate_" + i + "_percent");
            ids.add("candidate_" + i + "_perks");
            ids.add("candidate_" + i + "_skin");
        }
        IDS = List.copyOf(ids);
    }

    private final RoyalMayorsPlugin plugin;

    public Placeholders(RoyalMayorsPlugin plugin) {
        this.plugin = plugin;
    }

    public String resolve(OfflinePlayer player, String id) {
        MayorController controller = plugin.controller();
        if (controller == null) {
            return "";
        }
        Snapshot snap = controller.snapshot();
        Office office = Office.current();
        switch (id) {
            case "mayor":
                return office.mayor() == null ? plugin.messages().raw("none") : controller.name(office.mayor());
            case "mayor_id":
                return office.mayor() == null ? "" : office.mayor();
            case "mayor_skin":
                return skin(office.mayor());
            case "minister_skin":
                return skin(office.minister());
            case "last_number":
                return snap.lastClosed() == null ? "0" : Integer.toString(snap.lastClosed().number());
            case "last_winner":
                return snap.lastClosed() == null || snap.lastClosed().winner() == null
                        ? plugin.messages().raw("none") : controller.name(snap.lastClosed().winner());
            case "last_winner_id":
                return snap.lastClosed() == null || snap.lastClosed().winner() == null ? "" : snap.lastClosed().winner();
            case "last_minister":
                return snap.lastClosed() == null || snap.lastClosed().minister() == null
                        ? plugin.messages().raw("none") : controller.name(snap.lastClosed().minister());
            case "last_ballots":
                return snap.lastClosed() == null ? "0" : Integer.toString(snap.lastClosed().total());
            case "minister":
                return office.minister() == null ? plugin.messages().raw("none") : controller.name(office.minister());
            case "minister_id":
                return office.minister() == null ? "" : office.minister();
            case "phase":
                return plugin.messages().raw(snap.electionOpen() ? "phase-election" : "phase-term");
            case "time_left":
                if (snap.electionOpen()) {
                    return Durations.format(Duration.ofMillis(snap.election().closesAt() - snap.now()));
                }
                return snap.nextOpensAt() > 0
                        ? Durations.format(Duration.ofMillis(Math.max(0, snap.nextOpensAt() - snap.now())))
                        : "";
            case "election_number":
                return snap.election() == null ? "0" : Integer.toString(snap.election().number());
            case "ballots":
                return snap.totalBallots() < plugin.settings().hideResultsBelow ? plugin.messages().raw("results-hidden")
                        : Integer.toString(snap.totalBallots());
            case "voted":
                return Boolean.toString(player != null && controller.myBallot(player.getUniqueId()) != null);
            case "choice": {
                String mine = player == null ? null : controller.myBallot(player.getUniqueId());
                return mine == null ? "" : controller.name(mine);
            }
            case "perk_count":
                return Integer.toString(office.allPerks().size());
            default:
                break;
        }
        if (id.startsWith("perk_")) {
            String rest = id.substring(5);
            boolean description = rest.endsWith("_description");
            if (description) {
                rest = rest.substring(0, rest.length() - "_description".length());
            }
            int n = number(rest);
            List<String> perks = new ArrayList<>(office.allPerks());
            if (n < 1 || n > perks.size()) {
                return "";
            }
            String perkId = perks.get(n - 1);
            if (!description) {
                return controller.perkName(perkId);
            }
            Perk perk = plugin.content().perk(perkId);
            if (perk == null) {
                return "";
            }
            // the minister's perk is the one past the mayor's own, and has its own, smaller description
            boolean ministers = !office.mayorPerks().contains(perkId);
            List<String> lines = ministers && !perk.ministerDescription().isEmpty()
                    ? perk.ministerDescription() : perk.description();
            List<String> all = new ArrayList<>(lines);
            all.addAll(com.mystipixel.royalmayors.perk.PerkLayer.todayDescription(perkId));
            return String.join(" ", all);
        }
        if (id.startsWith("candidate_")) {
            String rest = id.substring(10);
            String suffix = "";
            int underscore = rest.indexOf('_');
            if (underscore > 0) {
                suffix = rest.substring(underscore + 1);
                rest = rest.substring(0, underscore);
            }
            int n = number(rest);
            List<DrawnCandidate> list = snap.electionOpen() ? snap.candidates() : List.of();
            if (n < 1 || n > list.size()) {
                return "";
            }
            DrawnCandidate d = list.get(n - 1);
            return switch (suffix) {
                case "id" -> d.candidateId();
                case "percent" -> controller.share(snap, d.candidateId());
                case "skin" -> skin(d.candidateId());
                case "perks" -> {
                    List<String> names = new ArrayList<>();
                    for (String perk : d.perks()) {
                        names.add(controller.perkName(perk));
                    }
                    yield String.join(", ", names);
                }
                default -> controller.name(d.candidateId());
            };
        }
        return null;
    }

    // a candidate's skin texture or player name, as written in its file; empty when none
    private String skin(String candidateId) {
        if (candidateId == null) {
            return "";
        }
        Candidate c = plugin.content().candidate(candidateId);
        return c == null || c.skin() == null ? "" : c.skin();
    }

    private static int number(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
