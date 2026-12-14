package org.pnx.beacon.proxy.link;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.pnx.beacon.api.messaging.DataStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * The network's shared key-value store, kept in memory and saved to {@code datastore.json}. Every change
 * is reported to a listener, which the link uses to keep each server's copy up to date.
 */
public final class SharedDataStore implements DataStore {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    /** Keeps the store a place for small shared state, not a database. */
    static final int MAX_KEY_LENGTH = 256;
    static final int MAX_VALUE_LENGTH = 64 * 1024;
    /**
     * Keys the store holds at most: a plugin writing a new key per player or per event would otherwise grow
     * the file, the memory and every linked server's copy without end.
     */
    static final int MAX_KEYS = 10_000;

    private final Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Map<String, String> values = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private volatile BiConsumer<String, String> listener = (key, value) -> {
    };
    /** Told about changes made on this proxy only, so the cluster can copy them. */
    private volatile BiConsumer<String, String> localChanges = (key, value) -> {
    };

    public SharedDataStore(Path file) {
        this.file = file;
    }

    public void load() {
        if (Files.notExists(file)) {
            return;
        }
        try {
            Map<String, String> loaded = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    new TypeToken<Map<String, String>>() {
                    }.getType());
            if (loaded != null) {
                loaded.forEach((key, value) -> {
                    if (key != null && value != null) {
                        values.put(key, value);
                    }
                });
            }
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Cannot read {}: {}", file, e.getMessage());
        }
    }

    /** Writes the store when it changed since the last save. */
    public void saveIfChanged() {
        if (!dirty.getAndSet(false)) {
            return;
        }
        try {
            org.pnx.beacon.proxy.util.AtomicFiles.writeString(file, gson.toJson(new TreeMap<>(values)));
        } catch (IOException e) {
            dirty.set(true);
            LOGGER.error("Cannot save {}: {}", file, e.getMessage());
        }
    }

    /** Called with (key, value) after every change; value is null for a removal. */
    void onChange(BiConsumer<String, String> listener) {
        this.listener = Objects.requireNonNull(listener);
    }

    public void onLocalChange(BiConsumer<String, String> localChanges) {
        this.localChanges = Objects.requireNonNull(localChanges);
    }

    /** A change made on another proxy: stored and passed to the linked servers, not sent back. */
    public void applyRemote(String key, String value) {
        if (value != null && !values.containsKey(key) && values.size() >= MAX_KEYS) {
            LOGGER.warn("Shared data is full ({} keys): the key {} set on another proxy is not kept", MAX_KEYS, key);
            return;
        }
        boolean changed = value == null ? values.remove(key) != null : !value.equals(values.put(key, value));
        if (changed) {
            dirty.set(true);
            listener.accept(key, value);
        }
    }

    @Override
    public Optional<String> get(String key) {
        return Optional.ofNullable(values.get(key));
    }

    @Override
    public void set(String key, String value) {
        if (value == null) {
            remove(key);
            return;
        }
        check(key, value);
        if (!values.containsKey(key) && values.size() >= MAX_KEYS) {
            throw new IllegalArgumentException("shared data is full (" + MAX_KEYS + " keys): remove keys before adding new ones");
        }
        if (!value.equals(values.put(key, value))) {
            dirty.set(true);
            listener.accept(key, value);
            localChanges.accept(key, value);
        }
    }

    @Override
    public void remove(String key) {
        if (values.remove(key) != null) {
            dirty.set(true);
            listener.accept(key, null);
            localChanges.accept(key, null);
        }
    }

    @Override
    public Map<String, String> entries(String prefix) {
        Map<String, String> result = new TreeMap<>();
        values.forEach((key, value) -> {
            if (key.startsWith(prefix == null ? "" : prefix)) {
                result.put(key, value);
            }
        });
        return result;
    }

    static void check(String key, String value) {
        if (key == null || key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("keys must be 1 to " + MAX_KEY_LENGTH + " characters long");
        }
        if (value != null && value.length() > MAX_VALUE_LENGTH) {
            throw new IllegalArgumentException("values are limited to " + MAX_VALUE_LENGTH + " characters");
        }
    }
}
