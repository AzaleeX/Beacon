package org.pnx.beacon.proxy.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Brings an existing config.yml up to date: top-level sections a newer Beacon added to the bundled
 * template are appended, with their comments, so new options are discoverable. Nothing the user wrote is
 * changed; the previous file is kept as {@code config.yml.bak}.
 */
final class ConfigMigrator {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final Pattern TOP_LEVEL_KEY = Pattern.compile("^([A-Za-z][\\w-]*):.*");
    /**
     * Sections added after the first release. Only these are appended: a section the user removed on
     * purpose (a server, the try list...) is never brought back with values they did not choose.
     */
    private static final List<String> ADDED_SECTIONS = List.of("groups", "routing", "firewall", "maintenance", "api", "console", "link", "queue", "accounts", "cluster", "scaling", "nethernet", "pairing", "database", "motds", "chat");

    private ConfigMigrator() {
    }

    /** Appends the sections of {@code template} missing from {@code file}; returns their names. */
    static List<String> addMissingSections(Path file, String template) throws IOException {
        String current = Files.readString(file, StandardCharsets.UTF_8);
        Map<?, ?> root;
        try {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(current);
            if (loaded != null && !(loaded instanceof Map)) {
                return List.of();
            }
            root = loaded == null ? Map.of() : (Map<?, ?>) loaded;
        } catch (YAMLException e) {
            // Broken YAML: the loader reports it; never touch a file we cannot read.
            return List.of();
        }

        StringBuilder appended = new StringBuilder();
        List<String> added = new ArrayList<>();
        topLevelBlocks(template).forEach((key, block) -> {
            if (!root.containsKey(key) && ADDED_SECTIONS.contains(key)) {
                appended.append('\n').append(block).append('\n');
                added.add(key);
            }
        });
        if (added.isEmpty()) {
            return added;
        }
        Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
        String separator = current.endsWith("\n") || current.isEmpty() ? "" : "\n";
        Files.writeString(file, current + separator + ConfigLoader.withSecrets(appended.toString()), StandardCharsets.UTF_8);
        LOGGER.info("Added new sections to {}: {} (previous file saved as {}.bak)", file.getFileName(),
                String.join(", ", added), file.getFileName());
        return added;
    }

    /**
     * Splits a YAML document into its top-level entries, each with the comment lines right above it and
     * everything up to the next entry.
     */
    static Map<String, String> topLevelBlocks(String yaml) {
        String[] lines = yaml.split("\r?\n", -1);
        List<Integer> keyLines = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            if (TOP_LEVEL_KEY.matcher(lines[i]).matches()) {
                keyLines.add(i);
            }
        }
        List<Integer> starts = new ArrayList<>();
        for (int keyLine : keyLines) {
            int start = keyLine;
            while (start > 0 && lines[start - 1].startsWith("#")) {
                start--;
            }
            starts.add(start);
        }
        Map<String, String> blocks = new LinkedHashMap<>();
        for (int i = 0; i < keyLines.size(); i++) {
            int end = i + 1 < starts.size() ? starts.get(i + 1) : lines.length;
            while (end > keyLines.get(i) + 1 && lines[end - 1].isBlank()) {
                end--;
            }
            String key = TOP_LEVEL_KEY.matcher(lines[keyLines.get(i)]).replaceFirst("$1");
            blocks.put(key, String.join("\n", List.of(lines).subList(starts.get(i), end)));
        }
        return blocks;
    }
}
