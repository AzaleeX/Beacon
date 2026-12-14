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
import java.util.List;
import java.util.Map;

/**
 * SQL storage for the proxy's persistent records, chosen in {@code database.type}: none (JSON files,
 * the default), a local SQLite database, or a MySQL server. A table is a list of JSON rows keyed by
 * an id, so the callers keep their existing in-memory models; only the persistence moves.
 * <p>
 * One connection is shared by every operation and re-opened only when it breaks. Accounts are saved
 * every few seconds and bans whenever they change, so the cost of a fresh MySQL handshake per write
 * would dominate; instead the few short statements here serialize on the connection's monitor. A call
 * that fails on a stale connection closes it and retries once, so a nightly MySQL restart is ridden
 * out without losing the record that was being written (the worst case is a single skipped row).
 * <p>
 * JDBC drivers are merged into the fat jar, where the SPI service files of both drivers cannot all
 * survive: the configured one is registered explicitly in {@link #open}.
 */
public final class SqlDatabase {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    /** Disabled singleton: every operation does nothing, only useful for "database.type: none". */
    static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    static final int SOCKET_TIMEOUT_MILLIS = 30_000;
    /** How long SQLite waits on a lock held by another connection before giving up. */
    static final int SQLITE_BUSY_MILLIS = 5_000;

    private static final SqlDatabase DISABLED = new SqlDatabase(null, null, null);

    private final String url;
    private final String user;
    private final String password;

    /** The shared connection, null until first use or after being closed on a failure. */
    private Connection connection;

    private SqlDatabase(String url, String user, String password) {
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
                    + "?useSSL=false&allowPublicKeyRetrieval=true&autoReconnect=true"
                    // A batch is sent as one statement; a MySQL that stops answering fails the call instead
                    // of holding the thread that saves bans and accounts forever.
                    + "&rewriteBatchedStatements=true&connectTimeout=" + CONNECT_TIMEOUT_MILLIS
                    + "&socketTimeout=" + SOCKET_TIMEOUT_MILLIS;
            user = settings.user();
            password = settings.password();
        }
        try {
            Class.forName(driver);
        } catch (ClassNotFoundException e) {
            LOGGER.error("The {} driver is missing; accounts and bans stay in their JSON files.", settings.type());
            return DISABLED;
        }
        SqlDatabase database = new SqlDatabase(url, user, password);
        try {
            database.run(() -> {
                try (Statement statement = database.connection().createStatement()) {
                    statement.executeUpdate("CREATE TABLE IF NOT EXISTS beacon_accounts ("
                            + "id TEXT PRIMARY KEY, data TEXT NOT NULL)");
                }
                try (Statement statement = database.connection().createStatement()) {
                    statement.executeUpdate("CREATE TABLE IF NOT EXISTS beacon_bans ("
                            + "id TEXT PRIMARY KEY, data TEXT NOT NULL)");
                }
            });
            LOGGER.info("Accounts and bans are stored in {} ({})", settings.type(), database.url);
        } catch (SQLException e) {
            LOGGER.error("Cannot open the {} database {}: {}", settings.type(), url, e.getMessage());
            return DISABLED;
        }
        return database;
    }

    public boolean enabled() {
        return this != DISABLED;
    }

    // ------------------------------------------------------------------ queries

    /** Every row of a table as id → JSON. Disabled storage reads as empty. */
    public Map<String, String> read(String table) {
        if (!enabled()) {
            return Map.of();
        }
        Map<String, String> rows = new LinkedHashMap<>();
        try {
            run(() -> {
                try (Statement statement = connection().createStatement();
                     ResultSet result = statement.executeQuery("SELECT id, data FROM " + table)) {
                    while (result.next()) {
                        rows.put(result.getString(1), result.getString(2));
                    }
                }
            });
        } catch (SQLException e) {
            LOGGER.error("Cannot read {} from the database: {}", table, e.getMessage());
        }
        return rows;
    }

    /** Writes one row, replacing the previous value of that id. No-op on disabled storage. */
    public void upsert(String table, String id, String data) {
        upsertAll(table, Map.of(id, data));
    }

    /** Writes many rows of a table, each replacing the previous value of its id. */
    public void upsertAll(String table, Map<String, String> rows) {
        if (!enabled() || rows.isEmpty()) {
            return;
        }
        boolean mysql = url.startsWith("jdbc:mysql");
        try {
            run(() -> {
                String upsert = "INSERT INTO " + table + " (id, data) VALUES (?, ?) "
                        + (mysql ? "ON DUPLICATE KEY UPDATE data = VALUES(data)"
                        : "ON CONFLICT (id) DO UPDATE SET data = excluded.data");
                inTransaction(() -> {
                    try (PreparedStatement statement = connection().prepareStatement(upsert)) {
                        for (Map.Entry<String, String> row : rows.entrySet()) {
                            statement.setString(1, row.getKey());
                            statement.setString(2, row.getValue());
                            statement.addBatch();
                        }
                        statement.executeBatch();
                    }
                });
            });
        } catch (SQLException e) {
            LOGGER.error("Cannot save {} row(s) to the database table {}: {}", rows.size(), table, e.getMessage());
        }
    }

    /** Removes one row; harmless when it is absent or the storage is disabled. */
    public void delete(String table, String id) {
        deleteAll(table, List.of(id));
    }

    /** Removes many rows of a table; harmless when a row is absent. */
    public void deleteAll(String table, List<String> ids) {
        if (!enabled() || ids.isEmpty()) {
            return;
        }
        try {
            run(() -> {
                inTransaction(() -> {
                    try (PreparedStatement statement = connection().prepareStatement(
                            "DELETE FROM " + table + " WHERE id = ?")) {
                        for (String id : ids) {
                            statement.setString(1, id);
                            statement.addBatch();
                        }
                        statement.executeBatch();
                    }
                });
            });
        } catch (SQLException e) {
            LOGGER.error("Cannot remove {} row(s) from the database table {}: {}", ids.size(), table, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ mechanics

    /** Closes the shared connection; the next use opens a fresh one. Called when the proxy stops. */
    public synchronized void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                LOGGER.debug("Cannot close the database connection: {}", e.getMessage());
            }
            connection = null;
        }
    }

    /** The operation using the shared connection; anything thrown elsewhere is re-thrown. */
    private interface Operation {
        void execute() throws SQLException;
    }

    /**
     * Runs the operation on the shared connection and gives it a second chance when the connection turned
     * out to be dead: a MySQL server restarted between two saves is the common failure. An error on a
     * connection that still works (a bad statement, a constraint) is the caller's, not a lost connection.
     */
    private synchronized void run(Operation operation) throws SQLException {
        try {
            operation.execute();
            return;
        } catch (SQLException failure) {
            if (connection != null && alive(connection)) {
                throw failure;
            }
            LOGGER.warn("The database connection was lost ({}), reopening", failure.getMessage());
        }
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // The connection is dead anyway.
            }
            connection = null;
        }
        // Second and last chance: anything else is reported by the caller.
        operation.execute();
    }

    private static boolean alive(Connection connection) {
        try {
            return connection.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    /**
     * One transaction for a whole batch: SQLite otherwise commits, and syncs the disk, once per row, so
     * saving a few hundred bans took a sync each.
     */
    private void inTransaction(Operation operation) throws SQLException {
        Connection current = connection();
        current.setAutoCommit(false);
        try {
            operation.execute();
            current.commit();
        } catch (SQLException | RuntimeException e) {
            try {
                current.rollback();
            } catch (SQLException ignored) {
                // The connection may be gone; the caller sees the first error.
            }
            throw e;
        } finally {
            try {
                current.setAutoCommit(true);
            } catch (SQLException ignored) {
                // Dead connection: the next run reopens it.
            }
        }
    }

    /** The shared connection, opened by the first caller that needs it and cached afterwards. */
    private Connection connection() throws SQLException {
        if (connection == null) {
            DriverManager.setLoginTimeout(CONNECT_TIMEOUT_MILLIS / 1000);
            connection = user == null ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password);
            if (url.startsWith("jdbc:sqlite")) {
                try (Statement pragmas = connection.createStatement()) {
                    pragmas.executeUpdate("PRAGMA journal_mode=WAL");
                    // With WAL, NORMAL keeps the database consistent after a crash and skips a sync per commit.
                    pragmas.executeUpdate("PRAGMA synchronous=NORMAL");
                    pragmas.executeUpdate("PRAGMA busy_timeout=" + SQLITE_BUSY_MILLIS);
                }
            }
        }
        return connection;
    }
}
