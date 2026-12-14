package org.pnx.beacon.proxy.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class AtomicFilesTest {

    @TempDir
    Path directory;

    @Test
    void writesReplacesAndLeavesNoTemporaryFile() throws Exception {
        Path file = directory.resolve("sub/dir/bans.json");
        AtomicFiles.writeString(file, "{\"first\":true}");
        AtomicFiles.writeString(file, "{\"é\":\"second\"}");
        assertEquals("{\"é\":\"second\"}", Files.readString(file, StandardCharsets.UTF_8));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(1, files.count());
        }
        try (var files = Files.list(file.getParent())) {
            assertFalse(files.anyMatch(f -> f.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void concurrentSavesOfOneFileNeverMixOrFail() throws Exception {
        Path file = directory.resolve("accounts.json");
        int writers = 8;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(writers);
        try {
            java.util.List<java.util.concurrent.Future<?>> runs = new java.util.ArrayList<>();
            for (int w = 0; w < writers; w++) {
                String text = Character.toString('a' + w).repeat(200_000);
                runs.add(pool.submit(() -> {
                    for (int i = 0; i < 10; i++) {
                        AtomicFiles.writeString(file, text);
                    }
                    return null;
                }));
            }
            for (var run : runs) {
                run.get();
            }
        } finally {
            pool.shutdown();
        }
        String result = Files.readString(file);
        assertEquals(200_000, result.length());
        assertEquals(1, result.chars().distinct().count(), "one writer's whole copy, never a mix");
        try (var files = Files.list(directory)) {
            assertFalse(files.anyMatch(f -> f.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void aBigFileIsWrittenWhole() throws Exception {
        Path file = directory.resolve("big.json");
        String text = "x".repeat(5 * 1024 * 1024);
        AtomicFiles.writeString(file, text);
        assertEquals(text.length(), Files.size(file));
    }
}
