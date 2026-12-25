package com.mystipixel.royalmayors.storage;

import com.mystipixel.royalcommon.storage.Tx;
import com.mystipixel.royalmayors.election.CandidateState;
import com.mystipixel.royalmayors.election.DrawnCandidate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Every query the plugin runs. Methods take an open {@link Tx} and do nothing outside it, so a retried
 * transaction is safe. Times are epoch milliseconds from the database clock where it matters.
 */
public final class Store {

    private final Database db;

    public Store(Database db) {
        this.db = db;
    }

    public Database database() {
        return db;
    }

    private String t(String name) {
        return db.t(name);
    }

    public long now(Tx tx) throws SQLException {
        try (Statement s = tx.connection().createStatement();
             ResultSet rs = s.executeQuery("SELECT " + tx.dialect().nowMillis())) {
            rs.next();
            return rs.getLong(1);
        }
    }

    // ---- elections ----

    public ElectionRow latestElection(Tx tx) throws SQLException {
        return oneElection(tx, "SELECT * FROM " + t("elections") + " ORDER BY id DESC LIMIT 1");
    }

    public ElectionRow election(Tx tx, long id) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT * FROM " + t("elections") + " WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? election(rs) : null;
            }
        }
    }

    /** Latest election whose voting really ran (not skipped), for "last result". */
    public ElectionRow lastClosed(Tx tx) throws SQLException {
        return oneElection(tx, "SELECT * FROM " + t("elections") + " WHERE status <> 'open' ORDER BY id DESC LIMIT 1");
    }

    public ElectionRow lastFinished(Tx tx) throws SQLException {
        return oneElection(tx, "SELECT * FROM " + t("elections") + " WHERE status IN ('tallied','extended') "
                + "ORDER BY id DESC LIMIT 1");
    }

    public List<ElectionRow> untalliedDue(Tx tx, long now) throws SQLException {
        List<ElectionRow> out = new ArrayList<>();
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT * FROM " + t("elections") + " WHERE status = 'open' AND closes_at <= ? ORDER BY id")) {
            ps.setLong(1, now);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(election(rs));
                }
            }
        }
        return out;
    }

    public int electionCount(Tx tx) throws SQLException {
        try (Statement s = tx.connection().createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + t("elections"))) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private ElectionRow oneElection(Tx tx, String sql) throws SQLException {
        try (Statement s = tx.connection().createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? election(rs) : null;
        }
    }

    private static ElectionRow election(ResultSet rs) throws SQLException {
        return new ElectionRow(rs.getLong("id"), rs.getInt("number"), rs.getLong("opens_at"), rs.getLong("closes_at"),
                rs.getString("status"), rs.getLong("seed"), rs.getString("winner"), rs.getString("minister"),
                rs.getInt("total"));
    }

    public long insertElection(Tx tx, int number, long opensAt, long closesAt, String status, long seed, long now)
            throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "INSERT INTO " + t("elections") + " (number, opens_at, closes_at, status, seed, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, number);
            ps.setLong(2, opensAt);
            ps.setLong(3, closesAt);
            ps.setString(4, status);
            ps.setLong(5, seed);
            ps.setLong(6, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    public void insertCandidates(Tx tx, long electionId, List<DrawnCandidate> candidates) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "INSERT INTO " + t("candidates") + " (election_id, candidate_id, perks, minister_perk, slot, special) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")) {
            for (DrawnCandidate c : candidates) {
                ps.setLong(1, electionId);
                ps.setString(2, c.candidateId());
                ps.setString(3, join(c.perks()));
                setNullable(ps, 4, c.ministerPerk());
                ps.setInt(5, c.slot());
                ps.setInt(6, c.special() ? 1 : 0);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public void deleteCandidates(Tx tx, long electionId) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "DELETE FROM " + t("candidates") + " WHERE election_id = ?")) {
            ps.setLong(1, electionId);
            ps.executeUpdate();
        }
    }

    public List<DrawnCandidate> candidates(Tx tx, long electionId) throws SQLException {
        List<DrawnCandidate> out = new ArrayList<>();
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT * FROM " + t("candidates") + " WHERE election_id = ? ORDER BY slot")) {
            ps.setLong(1, electionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new DrawnCandidate(rs.getString("candidate_id"), split(rs.getString("perks")),
                            rs.getString("minister_perk"), rs.getInt("slot"), rs.getInt("special") == 1));
                }
            }
        }
        return out;
    }

    public void finishElection(Tx tx, long id, String status, String winner, String minister, int total)
            throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "UPDATE " + t("elections") + " SET status = ?, winner = ?, minister = ?, total = ? "
                        + "WHERE id = ? AND status = 'open'")) {
            ps.setString(1, status);
            setNullable(ps, 2, winner);
            setNullable(ps, 3, minister);
            ps.setInt(4, total);
            ps.setLong(5, id);
            ps.executeUpdate();
        }
    }

    public void setCloses(Tx tx, long id, long closesAt) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "UPDATE " + t("elections") + " SET closes_at = ? WHERE id = ? AND status = 'open'")) {
            ps.setLong(1, closesAt);
            ps.setLong(2, id);
            ps.executeUpdate();
        }
    }

    /** Locks the newest election row, as the first read of the transaction; null when there is none. */
    public Long lockLatestElection(Tx tx) throws SQLException {
        try (Statement s = tx.connection().createStatement();
             ResultSet rs = s.executeQuery("SELECT id FROM " + t("elections") + " ORDER BY id DESC LIMIT 1"
                     + tx.dialect().forUpdate())) {
            return rs.next() ? rs.getLong(1) : null;
        }
    }

    /**
     * Serialises opening elections across servers: the lease holder's calendar and an admin's start both
     * take this row lock first, and elections.number is unique as a second guard.
     */
    public void lockCalendar(Tx tx) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                tx.dialect().insertIgnore() + " INTO " + t("state") + " (name, value) VALUES ('calendar', '1')")) {
            ps.executeUpdate();
        }
        tx.lock(t("state"), "name", "calendar");
    }

    /** Locks the election row for the rest of the transaction; casting and counting both take this lock. */
    public boolean lockElection(Tx tx, long id) throws SQLException {
        return tx.lock(t("elections"), "id", id);
    }

    // ---- candidate state ----

    public Map<String, CandidateState> states(Tx tx) throws SQLException {
        Map<String, CandidateState> out = new LinkedHashMap<>();
        try (Statement s = tx.connection().createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM " + t("candidate_state"))) {
            while (rs.next()) {
                String id = rs.getString("candidate_id");
                out.put(id, new CandidateState(id, split(rs.getString("held")), rs.getInt("gained") == 1));
            }
        }
        return out;
    }

    public void saveStates(Tx tx, Iterable<CandidateState> states) throws SQLException {
        try (PreparedStatement del = tx.connection().prepareStatement(
                "DELETE FROM " + t("candidate_state") + " WHERE candidate_id = ?");
             PreparedStatement ins = tx.connection().prepareStatement(
                     "INSERT INTO " + t("candidate_state") + " (candidate_id, held, gained) VALUES (?, ?, ?)")) {
            for (CandidateState state : states) {
                del.setString(1, state.candidateId());
                del.executeUpdate();
                ins.setString(1, state.candidateId());
                ins.setString(2, join(state.heldPerks()));
                ins.setInt(3, state.gainedLastTime() ? 1 : 0);
                ins.executeUpdate();
            }
        }
    }

    // ---- ballots ----

    public String ballotOf(Tx tx, long electionId, UUID player) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT candidate_id FROM " + t("ballots") + " WHERE election_id = ? AND player_uuid = ?")) {
            ps.setLong(1, electionId);
            ps.setString(2, player.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Other players who already cast a ballot from this address hash in this election. */
    public int othersOnHash(Tx tx, long electionId, String ipHash, UUID player) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT COUNT(*) FROM " + t("ballots") + " WHERE election_id = ? AND ip_hash = ? AND player_uuid <> ? "
                        + "AND candidate_id NOT LIKE '~%'")) {
            ps.setLong(1, electionId);
            ps.setString(2, ipHash);
            ps.setString(3, player.toString());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** How many of these players have a ballot that counts in this election. */
    public int ballotsOf(Tx tx, long electionId, java.util.Set<UUID> players) throws SQLException {
        int ballots = 0;
        for (UUID player : players) {
            String ballot = ballotOf(tx, electionId, player);
            if (ballot != null && !ballot.startsWith("~")) {
                ballots++;
            }
        }
        return ballots;
    }

    public void insertBallot(Tx tx, long electionId, UUID player, String candidate, long now, String ipHash,
                             String serverId) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "INSERT INTO " + t("ballots") + " (election_id, player_uuid, candidate_id, cast_at, ip_hash, server_id, "
                        + "rewarded) VALUES (?, ?, ?, ?, ?, ?, 1)")) {
            ps.setLong(1, electionId);
            ps.setString(2, player.toString());
            ps.setString(3, candidate);
            ps.setLong(4, now);
            setNullable(ps, 5, ipHash);
            ps.setString(6, serverId);
            ps.executeUpdate();
        }
    }

    public void updateBallot(Tx tx, long electionId, UUID player, String candidate, long now, String ipHash,
                             String serverId) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "UPDATE " + t("ballots") + " SET candidate_id = ?, cast_at = ?, ip_hash = ?, server_id = ? "
                        + "WHERE election_id = ? AND player_uuid = ?")) {
            ps.setString(1, candidate);
            ps.setLong(2, now);
            setNullable(ps, 3, ipHash);
            ps.setString(4, serverId);
            ps.setLong(5, electionId);
            ps.setString(6, player.toString());
            ps.executeUpdate();
        }
    }

    /** Bars one ballot; the address hash stays for the audit but no longer counts toward the cap. */
    public void voidBallot(Tx tx, long electionId, UUID player) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "UPDATE " + t("ballots") + " SET candidate_id = ? WHERE election_id = ? AND player_uuid = ?")) {
            ps.setString(1, com.mystipixel.royalmayors.election.ElectionService.BARRED);
            ps.setLong(2, electionId);
            ps.setString(3, player.toString());
            ps.executeUpdate();
        }
    }

    public int deleteBallot(Tx tx, long electionId, UUID player) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "DELETE FROM " + t("ballots") + " WHERE election_id = ? AND player_uuid = ?")) {
            ps.setLong(1, electionId);
            ps.setString(2, player.toString());
            return ps.executeUpdate();
        }
    }

    public int deleteBallots(Tx tx, long electionId) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "DELETE FROM " + t("ballots") + " WHERE election_id = ?")) {
            ps.setLong(1, electionId);
            return ps.executeUpdate();
        }
    }

    /** Drops ballots of elections more than {@code keep} elections back. */
    public int purgeBallots(Tx tx, long latestElectionId, int keep) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "DELETE FROM " + t("ballots") + " WHERE election_id <= ?")) {
            ps.setLong(1, latestElectionId - Math.max(1, keep));
            return ps.executeUpdate();
        }
    }

    public Map<String, Integer> counts(Tx tx, long electionId) throws SQLException {
        Map<String, Integer> out = new LinkedHashMap<>();
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT candidate_id, COUNT(*) FROM " + t("ballots") + " WHERE election_id = ? GROUP BY candidate_id")) {
            ps.setLong(1, electionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return out;
    }

    /** Ballots grouped by address hash, biggest groups first; for staff review. */
    public List<String[]> ipGroups(Tx tx, long electionId, int limit) throws SQLException {
        List<String[]> out = new ArrayList<>();
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT ip_hash, COUNT(*) AS n FROM " + t("ballots") + " WHERE election_id = ? AND ip_hash IS NOT NULL "
                        + "GROUP BY ip_hash HAVING COUNT(*) > 1 ORDER BY n DESC LIMIT " + Math.max(1, limit))) {
            ps.setLong(1, electionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new String[]{rs.getString(1), Integer.toString(rs.getInt(2))});
                }
            }
        }
        return out;
    }

    public List<String[]> ballotsOnHash(Tx tx, long electionId, String hashPrefix) throws SQLException {
        List<String[]> out = new ArrayList<>();
        if (hashPrefix == null || !hashPrefix.matches("[0-9a-f]{8,64}")) {
            return out;
        }
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT player_uuid, candidate_id FROM " + t("ballots") + " WHERE election_id = ? AND ip_hash LIKE ?")) {
            ps.setLong(1, electionId);
            ps.setString(2, hashPrefix + "%");
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new String[]{rs.getString(1), rs.getString(2)});
                }
            }
        }
        return out;
    }

    // ---- terms ----

    /** Whether anyone took office before {@code at}: false while a server waits for its first mayor. */
    public boolean termStartedBefore(Tx tx, long at) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT 1 FROM " + t("terms") + " WHERE started_at < ? LIMIT 1")) {
            ps.setLong(1, at);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public TermRow currentTerm(Tx tx) throws SQLException {
        try (Statement s = tx.connection().createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM " + t("terms") + " ORDER BY id DESC LIMIT 1")) {
            return rs.next() ? term(rs) : null;
        }
    }

    /** True only the first time: the ballot reward of this election is paid once per player. */
    public boolean claimBallotReward(Tx tx, long electionId, UUID player, long now) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(tx.dialect().insertIgnore() + " INTO "
                + t("ballot_rewards") + " (election_id, player_uuid, paid_at) VALUES (?, ?, ?)")) {
            ps.setLong(1, electionId);
            ps.setString(2, player.toString());
            ps.setLong(3, now);
            return ps.executeUpdate() > 0;
        }
    }

    /** Stores the final count of every drawn candidate of a counted election (zero included). */
    public void saveResults(Tx tx, long electionId, List<DrawnCandidate> candidates, Map<String, Integer> counts)
            throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(tx.dialect().insertIgnore() + " INTO "
                + t("election_results") + " (election_id, candidate_id, ballots, slot) VALUES (?, ?, ?, ?)")) {
            for (DrawnCandidate c : candidates) {
                ps.setLong(1, electionId);
                ps.setString(2, c.candidateId());
                ps.setInt(3, counts.getOrDefault(c.candidateId(), 0));
                ps.setInt(4, c.slot());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Saved results by election id, each in ballot order; elections counted before results were saved are missing. */
    public Map<Long, LinkedHashMap<String, Integer>> results(Tx tx, List<Long> electionIds) throws SQLException {
        Map<Long, LinkedHashMap<String, Integer>> out = new HashMap<>();
        if (electionIds.isEmpty()) {
            return out;
        }
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < electionIds.size(); i++) {
            in.append(i == 0 ? "?" : ", ?");
        }
        try (PreparedStatement ps = tx.connection().prepareStatement("SELECT election_id, candidate_id, ballots FROM "
                + t("election_results") + " WHERE election_id IN (" + in + ") ORDER BY election_id, slot")) {
            for (int i = 0; i < electionIds.size(); i++) {
                ps.setLong(i + 1, electionIds.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>()).put(rs.getString(2), rs.getInt(3));
                }
            }
        }
        return out;
    }

    public List<TermRow> history(Tx tx, int limit) throws SQLException {
        List<TermRow> out = new ArrayList<>();
        try (Statement s = tx.connection().createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM " + t("terms") + " ORDER BY id DESC LIMIT "
                     + Math.max(1, limit))) {
            while (rs.next()) {
                out.add(term(rs));
            }
        }
        return out;
    }

    public long insertTerm(Tx tx, Long electionId, String mayor, String minister, List<String> perks,
                           String ministerPerk, long startedAt, String source) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "INSERT INTO " + t("terms") + " (election_id, mayor, minister, perks, minister_perk, started_at, source) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            if (electionId == null) {
                ps.setNull(1, Types.BIGINT);
            } else {
                ps.setLong(1, electionId);
            }
            ps.setString(2, mayor);
            setNullable(ps, 3, minister);
            ps.setString(4, join(perks));
            setNullable(ps, 5, ministerPerk);
            ps.setLong(6, startedAt);
            ps.setString(7, source);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static TermRow term(ResultSet rs) throws SQLException {
        long election = rs.getLong("election_id");
        Long electionId = rs.wasNull() ? null : election;
        return new TermRow(rs.getLong("id"), electionId, rs.getString("mayor"), rs.getString("minister"),
                split(rs.getString("perks")), rs.getString("minister_perk"), rs.getLong("started_at"),
                rs.getString("source"));
    }

    // ---- players ----

    /**
     * Records that a player has been shown the result of an election. True only the first time, so the
     * one-time message on join goes out once even when the player joins two servers of a network at once.
     */
    public boolean claimResult(Tx tx, UUID player, long electionId) throws SQLException {
        // elections counted before this feature existed were already announced live: never repeat those
        String from = state(tx, "results-seen-from");
        if (from != null && electionId <= Long.parseLong(from)) {
            return false;
        }
        try (PreparedStatement ps = tx.connection().prepareStatement(
                tx.dialect().insertIgnore() + " INTO " + t("results_seen") + " (player_uuid, election_id) VALUES (?, ?)")) {
            ps.setString(1, player.toString());
            ps.setLong(2, electionId);
            if (ps.executeUpdate() > 0) {
                return true;
            }
        }
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "UPDATE " + t("results_seen") + " SET election_id = ? WHERE player_uuid = ? AND election_id < ?")) {
            ps.setLong(1, electionId);
            ps.setString(2, player.toString());
            ps.setLong(3, electionId);
            return ps.executeUpdate() > 0;
        }
    }

    /** Records the first time this server network saw the player; an earlier known time wins. */
    public void seen(Tx tx, UUID player, long firstSeen) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                tx.dialect().insertIgnore() + " INTO " + t("players") + " (player_uuid, first_seen) VALUES (?, ?)")) {
            ps.setString(1, player.toString());
            ps.setLong(2, firstSeen);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "UPDATE " + t("players") + " SET first_seen = ? WHERE player_uuid = ? AND first_seen > ?")) {
            ps.setLong(1, firstSeen);
            ps.setString(2, player.toString());
            ps.setLong(3, firstSeen);
            ps.executeUpdate();
        }
    }

    public Long firstSeen(Tx tx, UUID player) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT first_seen FROM " + t("players") + " WHERE player_uuid = ?")) {
            ps.setString(1, player.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    // ---- key/value state and audit ----

    public String state(Tx tx, String name) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "SELECT value FROM " + t("state") + " WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public void setState(Tx tx, String name, String value) throws SQLException {
        try (PreparedStatement del = tx.connection().prepareStatement(
                "DELETE FROM " + t("state") + " WHERE name = ?")) {
            del.setString(1, name);
            del.executeUpdate();
        }
        if (value == null) {
            return;
        }
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "INSERT INTO " + t("state") + " (name, value) VALUES (?, ?)")) {
            ps.setString(1, name);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    public void audit(Tx tx, long at, String actor, String action, String detail) throws SQLException {
        try (PreparedStatement ps = tx.connection().prepareStatement(
                "INSERT INTO " + t("audit") + " (at, actor, action, detail) VALUES (?, ?, ?, ?)")) {
            ps.setLong(1, at);
            ps.setString(2, actor.length() > 64 ? actor.substring(0, 64) : actor);
            ps.setString(3, action);
            setNullable(ps, 4, detail);
            ps.executeUpdate();
        }
    }

    public List<String> recentAudit(Tx tx, int limit) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = tx.connection().createStatement();
             ResultSet rs = s.executeQuery("SELECT at, actor, action, detail FROM " + t("audit")
                     + " ORDER BY id DESC LIMIT " + Math.max(1, limit))) {
            while (rs.next()) {
                out.add(java.time.Instant.ofEpochMilli(rs.getLong(1)) + " " + rs.getString(2) + " "
                        + rs.getString(3) + (rs.getString(4) == null ? "" : " " + rs.getString(4)));
            }
        }
        return out;
    }

    // ---- helpers ----

    static String join(List<String> ids) {
        return String.join(",", ids);
    }

    static List<String> split(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return new ArrayList<>(Arrays.asList(text.split(",")));
    }

    private static void setNullable(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

}
