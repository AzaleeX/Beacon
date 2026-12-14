package org.pnx.beacon.proxy.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.proxy.config.BeaconConfig;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlDatabaseTest {

    @TempDir
    Path directory;

    private SqlDatabase open() {
        SqlDatabase database = SqlDatabase.open(new BeaconConfig.Database("sqlite", "beacon-test.db",
                "", 0, "", "", ""), directory);
        assertTrue(database.enabled());
        return database;
    }

    @Test
    void largeBatchesAreSavedAndRemovedWhole() {
        SqlDatabase database = open();
        Map<String, String> rows = new LinkedHashMap<>();
        for (int i = 0; i < 2_000; i++) {
            rows.put("ban-" + i, "{\"n\":" + i + "}");
        }
        long start = System.nanoTime();
        database.upsertAll("beacon_bans", rows);
        long tookMillis = (System.nanoTime() - start) / 1_000_000;
        assertEquals(rows, database.read("beacon_bans"));
        // One transaction for the batch, not one disk sync per row.
        assertTrue(tookMillis < 5_000, "2000 rows took " + tookMillis + " ms");

        List<String> ids = new ArrayList<>(rows.keySet());
        database.deleteAll("beacon_bans", ids.subList(0, 1_500));
        assertEquals(500, database.read("beacon_bans").size());
        database.close();
    }

    @Test
    void updatesReplaceRowsAndTheConnectionReopensAfterClose() {
        SqlDatabase database = open();
        database.upsert("beacon_accounts", "a", "1");
        database.upsert("beacon_accounts", "a", "2");
        database.close();
        // The next use opens a fresh connection.
        assertEquals(Map.of("a", "2"), database.read("beacon_accounts"));
        database.close();
    }
}
