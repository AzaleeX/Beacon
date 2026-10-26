package org.pnx.beacon.proxy.store;

import org.pnx.beacon.proxy.config.BeaconConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SQL storage for the proxy's persistent records, chosen in {@code database.type}: none (JSON files,
 * the default), a local SQLite database, or a MySQL server. A table is a list of JSON rows keyed by
 * an id, so the callers keep their existing in-memory models; only the persistence moves.
 * <p>
 * Opening a connection is cheap (SQLite) and MySQL reconnects on demand, so every operation uses a
 * fresh connection instead of keeping one alive. JDBC drivers are merged into the fat jar, where the
 * SPI service files of both drivers cannot all survive: each one is registered explicitly here.
 */
public final class SqlDatabase {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    /** Disabled singleton: every operation does nothing, only useful for "database.type: none". */
    private static final SqlDatabase DISABLED = new SqlDatabase(null, null, null, null);

    private final String url;
    private final String user;
    private final String password;
    private final String driverClass;

    private SqlDatabase(String driverClass, String url, String user, String password) {
        this.driverClass = driverClass;
        this.url = url;
        this.user = user;
        this.password = password;
    }

    public static SqlDatabase disabled() {
        return DISABLED;
    }

    public static SqlDatabase open(BeaconConfig.Database settings, Path directory) {
        if (settings == null || settings.type().equalsIgnoreCase("none")) {
            return DISABLED;
        }
        String url;
        String driver;
        String user;
        String password;
        if (settings.type().equalsIgnoreCase("sqlite")) {
            driver = "org.sqlite.JDBC";
            url = "jdbc:sqlite:" + directory.resolve(settings.file()).toAbsolutePath()
                    .toString().replace('\\', '/');
            user = null;
            password = null;
        } else {
            driver = "com.mysql.cj.jdbc.Driver";
            url = "jdbc:mysql://" + settings.host() + ":" + settings.port() + "/" + settings.name()
                    + "?useSSL=false&allowPublicKeyRetrieval=true&autoReconnect=true";
            user = settings.user();
            password = settings.password();
        }
        try {
            Class.forName(driver);
        } catch (ClassNotFoundException e) {
            LOGGER.error("The {} driver is missing; accounts and bans stay in their JSON files.", settings.type());
            return DISABLED;
        }
        SqlDatabase database = new SqlDatabase(driver, url, user, password);
        try (Connection connection = database.connection()) {
            connection.createStatement().executeUpdate("CREATE TABLE IF NOT EXISTS beacon_accounts ("
                    + "id TEXT PRIMARY KEY, data TEXT NOT NULL)");
            connection.createStatement().executeUpdate("CREATE TABLE IF NOT EXISTS beacon_bans ("
                    + "id TEXT PRIMARY KEY, data TEXT NOT NULL)");
            LOGGER.info("Database {}: accounts and bans are stored in {}", settings.name(), settings.type());
        } catch (SQLException e) {
            LOGGER.error("Cannot open the {} database {}: {}", settings.type(), url, e.getMessage());
            return DISABLED;
        }
        return database;
    }

    public boolean enabled() {
        return this != DISABLED;
    }

    private Connection connection() throws SQLException {
        if (driverClass == null) {
            throw new IllegalStateException("The database is not configured: database.type disables SQL");
        }
        Connection connection;
        if (user == null) {
            connection = DriverManager.getConnection(url);
        } else {
            connection = DriverManager.getConnection(url, user, password);
        }
        if (url.startsWith("jdbc:sqlite")) {
            try (Statement journal = connection.createStatement()) {
                journal.executeUpdate("PRAGMA journal_mode=WAL");
            }
        }
        return connection;
    }

    /** Every row of a table as id → JSON. Disabled storage reads as empty. */
    public Map<String, String> read(String table) {
        Map<String, String> rows = new LinkedHashMap<>();
        if (!enabled()) {
            return rows;
        }
        try (Connection connection = connection()) {
            ResultSet result = connection.createStatement().executeQuery("SELECT id, data FROM " + table);
            while (result.next()) {
                rows.put(result.getString(1), result.getString(2));
            }
            return rows;
        } catch (SQLException e) {
            LOGGER.error("Cannot read {} from the database: {}", table, e.getMessage());
            return rows;
        }
    }

    /** Writes one row, replacing the previous value of that id. No-op on disabled storage. */
    public void upsert(String table, String id, String data) {
        if (!enabled()) {
            return;
        }
        try (Connection connection = connection()) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO " + table + " (id, data) VALUES (?, ?) "
                            + (url.startsWith("jdbc:mysql") ? "ON DUPLICATE KEY UPDATE data = VALUES(data)"
                            : "ON CONFLICT (id) DO UPDATE SET data = excluded.data"))) {
                statement.setString(1, id);
                statement.setString(2, data);
                statement.executeUpdate();
            }
        } catch (SQLException e) {
            LOGGER.error("Cannot save {} to the database: {}", table, e.getMessage());
        }
    }

    /** Removes one row; harmless when it is absent or the storage is disabled. */
    public void delete(String table, String id) {
        if (!enabled()) {
            return;
        }
        try (Connection connection = connection()) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM " + table + " WHERE id = ?")) {
                statement.setString(1, id);
                statement.executeUpdate();
            }
        } catch (SQLException e) {
            LOGGER.error("Cannot remove a row of {} from the database: {}", table, e.getMessage());
        }
    }
}
