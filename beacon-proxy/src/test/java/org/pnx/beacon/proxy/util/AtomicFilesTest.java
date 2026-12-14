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
        assertFalse(Files.exists(file.resolveSibling("bans.json.tmp")));
    }

    @Test
    void aBigFileIsWrittenWhole() throws Exception {
        Path file = directory.resolve("big.json");
        String text = "x".repeat(5 * 1024 * 1024);
        AtomicFiles.writeString(file, text);
        assertEquals(text.length(), Files.size(file));
    }
}
