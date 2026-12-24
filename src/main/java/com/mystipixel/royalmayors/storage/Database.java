package com.mystipixel.royalmayors.storage;

import com.mystipixel.royalcommon.storage.DatabaseSettings;
import com.mystipixel.royalcommon.storage.Dialect;
import com.mystipixel.royalcommon.storage.SchemaVersion;
import com.mystipixel.royalcommon.storage.TxRunner;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.ConfigurationSection;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Connection pool and schema. SQLite by default (one connection), MySQL or MariaDB for a network. */
public final class Database implements AutoCloseable {

    static final String OLD_PROPERTIES = "useSSL=false";
    static final String DEFAULT_PROPERTIES = "useSSL=false&allowPublicKeyRetrieval=true";
    public static final int SCHEMA_VERSION = 1;
    private static final Pattern PREFIX = Pattern.compile("[a-z][a-z0-9_]{0,15}");

    private final AutoCloseable pool;
    private final TxRunner tx;
    private final String prefix;

    private Database(AutoCloseable pool, TxRunner tx, String prefix) {
        this.pool = pool;
        this.tx = tx;
        this.prefix = prefix;
    }

    /**
     * Opens the pool through royal-common's opener (the same SQLite durability settings and MySQL lock timeout
     * as the other Royal plugins) and creates the tables. An unknown {@code storage.type} is an error: falling
     * back to SQLite would give a network server its own separate election.
     */
    public static Database open(File dataFolder, ConfigurationSection config, Logger logger) throws SQLException {
        String prefix = config == null ? "rm" : config.getString("table-prefix", "rm").toLowerCase(Locale.ROOT);
        if (!PREFIX.matcher(prefix).matches()) {
            logger.warning("storage.table-prefix '" + prefix + "' is not a plain name; using 'rm'.");
            prefix = "rm";
        }
        // MySQL 8 refuses the login without allowPublicKeyRetrieval when SSL is off. A config that still has the
        // old shipped value gets it too (in memory only; the file is not rewritten).
        if (config != null && OLD_PROPERTIES.equals(config.getString("mysql.properties"))) {
            config.set("mysql.properties", DEFAULT_PROPERTIES);
        }
        DatabaseSettings settings = DatabaseSettings.from(config)
                .poolName("RoyalMayors")
                .sqliteFile("mayors.db")
                .mysqlDatabase("royalmayors")
                .mysqlPoolSize(4)
                .mysqlProperties(DEFAULT_PROPERTIES)
                .mysqlMinPoolSize(2)
                .build();
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            logger.warning("Could not create " + dataFolder);
        }
        com.mystipixel.royalcommon.storage.Database common =
                com.mystipixel.royalcommon.storage.Database.open(settings, dataFolder, logger);
        try {
            Database db = new Database(common, common.tx(), prefix);
            db.migrate();
            return db;
        } catch (SQLException | RuntimeException e) {
            common.close();
            throw e;
        }
    }

    /** For tests: an already configured data source. */
    public static Database of(HikariDataSource pool, String prefix) throws SQLException {
        Database db = new Database(pool, new TxRunner(pool), prefix);
        db.migrate();
        return db;
    }

    private void migrate() throws SQLException {
        new SchemaVersion(tx, prefix).ensure(SCHEMA_VERSION, (connection, dialect, from, to) -> {
            if (from < 1) {
                createV1(connection, dialect);
            }
        });
        // kept outside the schema version, so an older build sharing the database still starts
        tx.inTransaction(x -> {
            try (Statement s = x.connection().createStatement()) {
                s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("results_seen") + " ("
                        + "player_uuid CHAR(36) NOT NULL PRIMARY KEY, election_id BIGINT NOT NULL)");
                // one row per paid ballot reward; outlives the ballot itself, so a reroll or purge can't pay twice
                s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("ballot_rewards") + " ("
                        + "election_id BIGINT NOT NULL, player_uuid CHAR(36) NOT NULL, paid_at BIGINT NOT NULL, "
                        + "PRIMARY KEY (election_id, player_uuid))");
                // final ballots per candidate of each counted election, for the history menu
                s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("election_results") + " ("
                        + "election_id BIGINT NOT NULL, candidate_id VARCHAR(64) NOT NULL, ballots INT NOT NULL, "
                        + "slot INT NOT NULL, PRIMARY KEY (election_id, candidate_id))");
                // set once, when the table is first made: results up to here are not shown on join
                s.executeUpdate(x.dialect().insertIgnore() + " INTO " + t("state") + " (name, value) "
                        + "SELECT 'results-seen-from', CAST(COALESCE(MAX(id), 0) AS CHAR) FROM " + t("elections")
                        + " WHERE status <> 'open'");
            }
            return null;
        });
    }

    private void createV1(Connection connection, Dialect dialect) throws SQLException {
        String id = dialect == Dialect.MYSQL ? "BIGINT PRIMARY KEY AUTO_INCREMENT" : "INTEGER PRIMARY KEY AUTOINCREMENT";
        String text = dialect == Dialect.MYSQL ? "TEXT" : "TEXT";
        try (Statement s = connection.createStatement()) {
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("elections") + " ("
                    + "id " + id + ", number INT NOT NULL UNIQUE, opens_at BIGINT NOT NULL, closes_at BIGINT NOT NULL, "
                    + "status VARCHAR(16) NOT NULL, seed BIGINT NOT NULL, winner VARCHAR(64), minister VARCHAR(64), "
                    + "total INT NOT NULL DEFAULT 0, created_at BIGINT NOT NULL)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("candidates") + " ("
                    + "election_id BIGINT NOT NULL, candidate_id VARCHAR(64) NOT NULL, perks " + text + " NOT NULL, "
                    + "minister_perk VARCHAR(64), slot INT NOT NULL, special INT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (election_id, candidate_id))");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("candidate_state") + " ("
                    + "candidate_id VARCHAR(64) NOT NULL PRIMARY KEY, held " + text + " NOT NULL, gained INT NOT NULL)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("ballots") + " ("
                    + "election_id BIGINT NOT NULL, player_uuid CHAR(36) NOT NULL, candidate_id VARCHAR(64) NOT NULL, "
                    + "cast_at BIGINT NOT NULL, ip_hash VARCHAR(64), server_id VARCHAR(64) NOT NULL, "
                    + "rewarded INT NOT NULL DEFAULT 0, PRIMARY KEY (election_id, player_uuid)"
                    // MySQL has no CREATE INDEX IF NOT EXISTS, so the index lives in the table there
                    + (dialect == Dialect.MYSQL ? ", INDEX " + t("ballots_ip") + " (election_id, ip_hash)" : "") + ")");
            if (dialect != Dialect.MYSQL) {
                s.executeUpdate("CREATE INDEX IF NOT EXISTS " + t("ballots_ip") + " ON " + t("ballots")
                        + " (election_id, ip_hash)");
            }
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("terms") + " ("
                    + "id " + id + ", election_id BIGINT, mayor VARCHAR(64) NOT NULL, minister VARCHAR(64), "
                    + "perks " + text + " NOT NULL, minister_perk VARCHAR(64), started_at BIGINT NOT NULL, "
                    + "source VARCHAR(16) NOT NULL)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("players") + " ("
                    + "player_uuid CHAR(36) NOT NULL PRIMARY KEY, first_seen BIGINT NOT NULL)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("state") + " ("
                    + "name VARCHAR(64) NOT NULL PRIMARY KEY, value VARCHAR(255) NOT NULL)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS " + t("audit") + " ("
                    + "id " + id + ", at BIGINT NOT NULL, actor VARCHAR(64) NOT NULL, action VARCHAR(32) NOT NULL, "
                    + "detail " + text + ")");
        }
    }

    public String t(String name) {
        return prefix + "_" + name;
    }

    public String prefix() {
        return prefix;
    }

    public TxRunner tx() {
        return tx;
    }

    public Dialect dialect() {
        return tx.dialect();
    }

    @Override
    public void close() {
        try {
            pool.close();
        } catch (Exception e) {
            // closing a pool does not fail in a way worth reporting at shutdown
        }
    }
}
