package org.pnx.beacon.proxy.link;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedDataStoreTest {

    @TempDir
    Path directory;

    @Test
    void aFullStoreRefusesNewKeysButStillUpdatesAndRemoves() {
        SharedDataStore store = new SharedDataStore(directory.resolve("datastore.json"));
        for (int i = 0; i < SharedDataStore.MAX_KEYS; i++) {
            store.set("key." + i, "v");
        }
        assertThrows(IllegalArgumentException.class, () -> store.set("one.more", "v"));
        store.applyRemote("remote.more", "v");
        assertTrue(store.get("remote.more").isEmpty(), "a remote change cannot grow a full store either");

        store.set("key.1", "changed");
        assertEquals("changed", store.get("key.1").orElseThrow());
        store.remove("key.2");
        store.set("one.more", "fits again");
        assertEquals(SharedDataStore.MAX_KEYS, store.entries("").size());
    }

    @Test
    void savedStoreIsReadBack() {
        Path file = directory.resolve("datastore.json");
        SharedDataStore store = new SharedDataStore(file);
        store.set("network.event", "{\"on\":true}");
        store.saveIfChanged();
        SharedDataStore reread = new SharedDataStore(file);
        reread.load();
        assertEquals("{\"on\":true}", reread.get("network.event").orElseThrow());
    }
}
