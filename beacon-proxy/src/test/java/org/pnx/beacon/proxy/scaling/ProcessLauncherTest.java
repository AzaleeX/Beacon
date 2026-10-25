package org.pnx.beacon.proxy.scaling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProcessLauncherTest {

    @Test
    void templatesArePersonalised(@TempDir Path dir) throws Exception {
        Path template = Files.createDirectories(dir.resolve("template"));
        Files.writeString(template.resolve("pnx.yml"), "settings:\n  motd: \"{{NAME}}\"\n  port: 19132\n");
        Path plugin = Files.createDirectories(template.resolve("plugins/Beacon-PNX"));
        Files.writeString(plugin.resolve("config.yml"), "link:\n  server-name: \"{{NAME}}\"\n");
        byte[] binary = {0, 1, 2, '{', '{', 'N', 'A', 'M', 'E', '}', '}'};
        Files.write(template.resolve("pnx.jar"), binary);

        Path target = dir.resolve("servers/arena-3");
        ProcessLauncher.copyTemplate(template, target, "arena-3", 19507);

        String pnx = Files.readString(target.resolve("pnx.yml"));
        assertTrue(pnx.contains("port: 19507"), pnx);
        assertTrue(pnx.contains("motd: \"arena-3\""), pnx);
        assertEquals("link:\n  server-name: \"arena-3\"\n", Files.readString(target.resolve("plugins/Beacon-PNX/config.yml")));
        assertArrayEquals(binary, Files.readAllBytes(target.resolve("pnx.jar")), "binaries are copied as they are");

        ProcessLauncher.deleteTree(target);
        assertFalse(Files.exists(target));
    }
}
