package org.pnx.beacon.proxy.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Applies the wizard's answers to the default config.yml. Only the values change: every comment of the
 * template stays, so the written file documents itself like a default one.
 */
final class ConfigWriter {

    private ConfigWriter() {
    }

    /** @param template the default config.yml, secrets already filled in */
    static String render(SetupAnswers answers, String template) {
        List<String> lines = new ArrayList<>(List.of(template.split("\r?\n", -1)));
        set(lines, "listener", "port", Integer.toString(answers.port));
        set(lines, "listener", "motd", quote(answers.motd));
        set(lines, "listener", "max-players", Integer.toString(answers.maxPlayers));
        setTopLevel(lines, "online-mode", Boolean.toString(answers.onlineMode));
        set(lines, "forwarding", "mode", answers.forwarding);
        // Players reach the NetherNet signaling on the listener's port: move them together.
        set(lines, "nethernet", "port", Integer.toString(answers.port));

        List<String> servers = new ArrayList<>();
        servers.add("servers:");
        for (SetupAnswers.Server server : answers.servers) {
            servers.add("  " + server.name() + ":");
            servers.add("    address: " + quote(server.address()));
            servers.add("    # When true, players need the permission beacon.server." + server.name() + " to join it.");
            servers.add("    restricted: " + server.restricted());
            servers.add("    # raknet (every server software) or nethernet (WebRTC; the address is its signaling port, TCP).");
            servers.add("    transport: " + server.transport());
        }
        replaceSection(lines, "servers", servers);
        replaceSection(lines, "try", List.of("try:", "  - " + answers.firstServer));

        set(lines, "database", "type", answers.database);
        set(lines, "database", "file", quote(answers.databaseFile));
        set(lines, "database", "host", quote(answers.databaseHost));
        set(lines, "database", "port", Integer.toString(answers.databasePort));
        set(lines, "database", "name", quote(answers.databaseName));
        set(lines, "database", "user", quote(answers.databaseUser));
        set(lines, "database", "password", quote(answers.databasePassword));

        set(lines, "api", "enabled", Boolean.toString(answers.api));
        set(lines, "api", "port", Integer.toString(answers.apiPort));

        String content = String.join("\n", lines);
        return content.endsWith("\n") ? content : content + "\n";
    }

    /** Index of the line {@code name:} at the top level, or -1. */
    private static int section(List<String> lines, String name) {
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.equals(name + ":") || line.startsWith(name + ": ")) {
                return i;
            }
        }
        return -1;
    }

    /** First line after {@code start} that opens another top-level key (comments and blanks belong to no one). */
    private static int sectionEnd(List<String> lines, int start) {
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!line.isEmpty() && !line.startsWith(" ") && !line.startsWith("#")) {
                return i;
            }
        }
        return lines.size();
    }

    /** Sets {@code key} directly under the top-level {@code section}; fails loudly if the template lacks it. */
    private static void set(List<String> lines, String section, String key, String value) {
        int start = section(lines, section);
        if (start < 0) {
            throw new IllegalStateException("config template has no " + section + " section");
        }
        int end = sectionEnd(lines, start);
        String prefix = "  " + key + ":";
        for (int i = start + 1; i < end; i++) {
            String line = lines.get(i);
            if (line.equals(prefix) || line.startsWith(prefix + " ")) {
                lines.set(i, prefix + " " + value);
                return;
            }
        }
        throw new IllegalStateException("config template has no " + section + "." + key);
    }

    private static void setTopLevel(List<String> lines, String key, String value) {
        int index = section(lines, key);
        if (index < 0) {
            throw new IllegalStateException("config template has no " + key);
        }
        lines.set(index, key + ": " + value);
    }

    /** Replaces a whole top-level section, keeping the comments that follow it for the next one. */
    private static void replaceSection(List<String> lines, String section, List<String> replacement) {
        int start = section(lines, section);
        if (start < 0) {
            throw new IllegalStateException("config template has no " + section + " section");
        }
        int end = sectionEnd(lines, start);
        // Comments right above the next key describe that key: keep them.
        while (end - 1 > start && (lines.get(end - 1).startsWith("#") || lines.get(end - 1).isEmpty())) {
            end--;
        }
        lines.subList(start, end).clear();
        lines.addAll(start, replacement);
    }

    /** A double-quoted YAML string. */
    static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : (value == null ? "" : value).toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
