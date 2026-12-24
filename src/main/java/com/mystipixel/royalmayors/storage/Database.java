package com.mystipixel.royalmayors.storage;

import com.mystipixel.royalcommon.storage.Dialect;
import com.mystipixel.royalcommon.storage.SchemaVersion;
import com.mystipixel.royalcommon.storage.TxRunner;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.ConfigurationSection;

import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Connection pool and schema. SQLite by default (one connection), MySQL or MariaDB for a network. */
public final class Database implements AutoCloseable {

    public static final int SCHEMA_VERSION = 1;
    private static final Pattern PREFIX = Pattern.compile("[a-z][a-z0-9_]{0,15}");

    private final HikariDataSource pool;
    private final TxRunner tx;
    private final String prefix;

    private Database(HikariDataSource pool, TxRunner tx, String prefix) {
        this.pool = pool;
        this.tx = tx;
        this.prefix = prefix;
    }

    public static Database open(File dataFolder, ConfigurationSection config, Logger logger) throws SQLException {
        String type = config == null ? "sqlite" : config.getString("type", "sqlite").toLowerCase(Locale.ROOT);
        String prefix = config == null ? "rm" : config.getString("table-prefix", "rm").toLowerCase(Locale.ROOT);
        if (!PREFIX.matcher(prefix).matches()) {
            logger.warning("storage.table-prefix '" + prefix + "' is not a plain name; using 'rm'.");
            prefix = "rm";
        }
        if (!type.equals("sqlite") && !type.equals("mysql") && !type.equals("mariadb")) {
            // kept on SQLite so the server keeps running, but said loudly: on a network this server would run
            // its own separate election
            logger.severe("storage.type '" + type + "' is not sqlite, mysql or mariadb. Using SQLite for this "
                    + "server only. Fix storage.type in config.yml if servers should share one election.");
        }
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("RoyalMayors");
        if (type.equals("mysql") || type.equals("mariadb")) {
            ConfigurationSection my = config.getConfigurationSection("mysql");
            String host = my == null ? "localhost" : my.getString("host", "localhost");
            int port = my == null ? 3306 : my.getInt("port", 3306);
            String database = my == null ? "royalmayors" : my.getString("database", "royalmayors");
            String props = my == null ? "useSSL=false" : my.getString("properties", "useSSL=false");
            load("com.mysql.cj.jdbc.Driver", logger);
            hikari.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database + "?" + props);
            hikari.setDriverClassName("com.mysql.cj.jdbc.Driver");
            hikari.setUsername(my == null ? "root" : my.getString("username", "root"));
            hikari.setPassword(my == null ? "" : my.getString("password", ""));
            hikari.setMaximumPoolSize(Math.max(2, my == null ? 4 : my.getInt("pool-size", 4)));
        } else {
            if (!dataFolder.exists() && !dataFolder.mkdirs()) {
                logger.warning("Could not create " + dataFolder);
            }
            String fileName = config == null ? "mayors.db" : config.getString("sqlite-file", "mayors.db");
            File file = new File(dataFolder, fileName);
            load("org.sqlite.JDBC", logger);
            hikari.setJdbcUrl("jdbc:sqlite:" + file.getAbsolutePath());
            hikari.setDriverClassName("org.sqlite.JDBC");
            hikari.setMaximumPoolSize(1);
            Properties props = new Properties();
            props.setProperty("journal_mode", "WAL");
            props.setProperty("busy_timeout", "5000");
            hikari.setDataSourceProperties(props);
        }
        HikariDataSource pool = new HikariDataSource(hikari);
        try {
            TxRunner runner = new TxRunner(pool);
            Database db = new Database(pool, runner, prefix);
            db.migrate();
            return db;
        } catch (SQLException | RuntimeException e) {
            pool.close();
            throw e;
        }
    }

    /** For tests: an already configured data source. */
    public static Database of(HikariDataSource pool, String prefix) throws SQLException {
        Database db = new Database(pool, new TxRunner(pool), prefix);
        db.migrate();
        return db;
    }

    private static void load(String driver, Logger logger) {
        try {
            Class.forName(driver, true, Database.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            logger.warning("JDBC driver not on the classpath: " + driver);
        }
    }

    private void migrate() throws SQLException {
        new SchemaVersion(tx, prefix).ensure(SCHEMA_VERSION, (connection, dialect, from, to) -> {
            if (from < 1) {
                createV1(connection, dialect);
            }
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
        pool.close();
    }
}
