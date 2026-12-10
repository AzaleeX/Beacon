package org.pnx.beacon.proxy.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

public final class SetupWizard {

    private static final String RESET = "\u001B[0m";
    private static final String BOLD = "\u001B[1m";
    private static final String DIM = "\u001B[2m";
    private static final String CYAN = "\u001B[36m";
    private static final String GREEN = "\u001B[32m";
    private static final String YELLOW = "\u001B[33m";
    private static final String RED = "\u001B[31m";
    private static final String BLUE = "\u001B[34m";

    private static final Logger LOGGER = LoggerFactory.getLogger(SetupWizard.class);

    private SetupWizard() {
    }

    public static boolean runIfNeeded(Path dataDirectory, Path configFile, boolean forced) {
        if (!forced && Files.exists(configFile)) {
            return false;
        }
        if (System.console() == null) {
            return false;
        }
        try {
            if (forced && Files.exists(configFile)) {
                Path backup = configFile.resolveSibling(configFile.getFileName() + ".bak");
                Files.copy(configFile, backup, StandardCopyOption.REPLACE_EXISTING);
                info("Existing config backed up to " + backup.getFileName() + ".");
            }
            return run(dataDirectory, configFile);
        } catch (Exception e) {
            LOGGER.warn("Setup wizard failed: {}", e.getMessage());
            return false;
        }
    }

    public static boolean runIfNeeded(Path dataDirectory, Path configFile) {
        return runIfNeeded(dataDirectory, configFile, false);
    }

    static boolean run(Path dataDirectory, Path configFile) throws IOException {
        Scanner in = new Scanner(System.in);

        clear();
        title("Beacon setup wizard");
        System.out.println(DIM + "  Configure your proxy in a few steps. Press Enter to keep the value in brackets." + RESET);
        System.out.println();

        int port = 19132;
        String motd = "§bBeacon §7Network";
        int maxPlayers = 500;
        boolean onlineMode = true;
        List<ServerSpec> servers = new ArrayList<>();
        servers.add(new ServerSpec("lobby", "127.0.0.1:19133", false));
        String tryServer = "lobby";
        String fwdMode = "beacon";
        String dbType = "none";
        String dbFile = "beacon.db";
        String dbHost = "127.0.0.1";
        int dbPort = 3306;
        String dbName = "beacon";
        String dbUser = "beacon";
        String dbPass = "";
        boolean apiEnabled = false;

        int step = 0;
        final int totalSteps = 6;
        boolean done = false;
        while (!done) {
            step = Math.max(1, Math.min(step + 1, totalSteps));
            switch (step) {
                case 1 -> {
                    stepHeader(1, totalSteps, "Listener");
                    port = askInt(in, "UDP port players connect to", port, 1, 65535);
                    motd = askString(in, "MOTD (server list)", motd);
                    maxPlayers = askInt(in, "Max players", maxPlayers, 1, 1_000_000);
                    onlineMode = askBool(in, "Online mode (Xbox Live verification)", onlineMode);
                }
                case 2 -> {
                    stepHeader(2, totalSteps, "Backend servers");
                    System.out.println(DIM + "  Add your servers. Leave the name empty to finish." + RESET);
                    List<ServerSpec> newServers = new ArrayList<>();
                    while (true) {
                        String name = askString(in, "Server name (empty to finish)", newServers.isEmpty() ? "lobby" : "");
                        if (name.isBlank()) {
                            if (newServers.isEmpty()) {
                                newServers.add(new ServerSpec("lobby", "127.0.0.1:19133", false));
                                info("  No server added; using default 'lobby' (127.0.0.1:19133).");
                            }
                            break;
                        }
                        if (name.contains(" ")) {
                            warn("  Names cannot contain spaces. Try again.");
                            continue;
                        }
                        String address = askString(in, "  Address (host:port)", "127.0.0.1:19133");
                        boolean restricted = askBool(in, "  Restricted (permission required)", false);
                        newServers.add(new ServerSpec(name, address, restricted));
                    }
                    servers = newServers;
                    if (servers.size() == 1) {
                        tryServer = servers.get(0).name;
                    } else {
                        tryServer = askString(in, "Server players join first", servers.get(0).name);
                    }
                }
                case 3 -> {
                    stepHeader(3, totalSteps, "Forwarding");
                    System.out.println(DIM + "  beacon  - signed with a secret (needs Beacon-PNX) [recommended]" + RESET);
                    System.out.println(DIM + "  waterdog - WaterdogPE claims only (not signed)" + RESET);
                    System.out.println(DIM + "  none    - nothing forwarded" + RESET);
                    fwdMode = askChoice(in, "Forwarding mode", List.of("beacon", "waterdog", "none"), fwdMode);
                }
                case 4 -> {
                    stepHeader(4, totalSteps, "Database");
                    System.out.println(DIM + "  none   - flat files [default]" + RESET);
                    System.out.println(DIM + "  sqlite - local SQLite database" + RESET);
                    System.out.println(DIM + "  mysql  - shared MySQL server" + RESET);
                    dbType = askChoice(in, "Database type", List.of("none", "sqlite", "mysql"), dbType);
                    if (dbType.equals("mysql")) {
                        dbHost = askString(in, "  MySQL host", dbHost);
                        dbPort = askInt(in, "  MySQL port", dbPort, 1, 65535);
                        dbName = askString(in, "  MySQL database name", dbName);
                        dbUser = askString(in, "  MySQL user", dbUser);
                        dbPass = askString(in, "  MySQL password", dbPass);
                    } else if (dbType.equals("sqlite")) {
                        dbFile = askString(in, "  SQLite file", dbFile);
                    }
                }
                case 5 -> {
                    stepHeader(5, totalSteps, "REST API / WebSocket");
                    apiEnabled = askBool(in, "Enable the REST API for monitoring and panels", apiEnabled);
                }
                case 6 -> {
                    stepHeader(6, totalSteps, "Summary");
                    System.out.println();
                    System.out.println(BOLD + "  Listener" + RESET);
                    kv("Port", String.valueOf(port));
                    kv("MOTD", motd);
                    kv("Max players", String.valueOf(maxPlayers));
                    kv("Online mode", String.valueOf(onlineMode));
                    System.out.println(BOLD + "  Servers" + RESET);
                    for (ServerSpec s : servers) {
                        kv(s.name, s.address + (s.restricted ? " (restricted)" : ""));
                    }
                    kv("First join", tryServer);
                    System.out.println(BOLD + "  Forwarding" + RESET);
                    kv("Mode", fwdMode);
                    System.out.println(BOLD + "  Database" + RESET);
                    kv("Type", dbType);
                    if (dbType.equals("mysql")) {
                        kv("Host", dbHost + ":" + dbPort);
                        kv("Database", dbName);
                        kv("User", dbUser);
                    } else if (dbType.equals("sqlite")) {
                        kv("File", dbFile);
                    }
                    System.out.println(BOLD + "  API" + RESET);
                    kv("Enabled", String.valueOf(apiEnabled));
                    System.out.println();

                    String confirm = askString(in, "Write config.yml? (y/n)", "y");
                    if (confirm.equalsIgnoreCase("n") || confirm.equalsIgnoreCase("no")) {
                        warn("Cancelled. No file written.");
                        return false;
                    }
                    if (confirm.equalsIgnoreCase("back")) {
                        step = 5;
                        continue;
                    }
                    done = true;
                }
            }
        }

        String secret = ConfigLoader.randomSecret();
        String apiToken = ConfigLoader.randomSecret();

        String template = ConfigLoader.withSecrets(ConfigLoader.defaultTemplate());
        List<String> lines = new ArrayList<>(List.of(template.split("\r?\n", -1)));

        replaceFirstScalar(lines, "  port: 19132", "  port: " + port);
        replaceFirstScalar(lines, "  motd: \"§bBeacon §7Network\"", "  motd: " + yamlString(motd));
        replaceFirstScalar(lines, "  max-players: 500", "  max-players: " + maxPlayers);
        replaceFirstScalar(lines, "online-mode: true", "online-mode: " + onlineMode);
        replaceFirstScalar(lines, "  mode: beacon", "  mode: " + fwdMode);
        replaceSecret(lines, secret);

        int serversIdx = indexOfTopLevel(lines, "servers:");
        int groupsIdx = indexOfTopLevel(lines, "groups:");
        if (serversIdx >= 0 && groupsIdx > serversIdx) {
            List<String> newBlock = new ArrayList<>();
            newBlock.add("servers:");
            for (ServerSpec s : servers) {
                newBlock.add("  " + s.name + ":");
                newBlock.add("    address: " + yamlString(s.address));
                newBlock.add("    restricted: " + s.restricted);
            }
            replaceRange(lines, serversIdx, groupsIdx, newBlock);
        }

        int tryIdx = indexOfTopLevel(lines, "try:");
        int fallbackIdx = indexOfTopLevel(lines, "fallback:");
        if (tryIdx >= 0 && fallbackIdx > tryIdx) {
            List<String> newBlock = new ArrayList<>();
            newBlock.add("try:");
            newBlock.add("  - " + tryServer);
            replaceRange(lines, tryIdx, fallbackIdx, newBlock);
        }

        replaceDatabase(lines, dbType, dbFile, dbHost, dbPort, dbName, dbUser, dbPass);

        if (apiEnabled) {
            replaceApi(lines, apiToken);
        } else {
            disableApi(lines);
        }

        String content = String.join("\n", lines);
        if (!content.endsWith("\n")) {
            content += "\n";
        }
        Files.writeString(configFile, content, StandardCharsets.UTF_8);

        System.out.println();
        success("config.yml written to " + configFile.toAbsolutePath());
        info("Forwarding secret: " + secret);
        if (apiEnabled) {
            info("API token:         " + apiToken);
        }
        System.out.println(DIM + "  Starting Beacon..." + RESET);
        System.out.println();
        return true;
    }

    private static void title(String t) {
        int width = 60;
        System.out.println(CYAN + BOLD + "╔" + "═".repeat(width - 2) + "╗" + RESET);
        int pad = (width - 2 - t.length()) / 2;
        System.out.println(CYAN + BOLD + "║" + " ".repeat(pad) + t + " ".repeat(width - 2 - pad - t.length()) + "║" + RESET);
        System.out.println(CYAN + BOLD + "╚" + "═".repeat(width - 2) + "╝" + RESET);
    }

    private static void stepHeader(int n, int total, String name) {
        System.out.println();
        System.out.println(BOLD + BLUE + "  Step " + n + " of " + total + "  ·  " + name + RESET);
        System.out.println(DIM + "  " + "─".repeat(50) + RESET);
    }

    private static void clear() {
        System.out.print("\u001B[2J\u001B[H");
    }

    private static void info(String msg) {
        System.out.println(GREEN + "  ✓ " + RESET + msg);
    }

    private static void success(String msg) {
        System.out.println(GREEN + BOLD + "  ✓ " + msg + RESET);
    }

    private static void warn(String msg) {
        System.out.println(YELLOW + "  ! " + msg + RESET);
    }

    private static void kv(String k, String v) {
        System.out.printf("    %-16s %s%n", k + ":", v);
    }

    private static int indexOfTopLevel(List<String> lines, String key) {
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if ((line.equals(key) || line.startsWith(key)) && !line.startsWith(" ")) {
                return i;
            }
        }
        return -1;
    }

    private static void replaceRange(List<String> lines, int start, int end, List<String> replacement) {
        for (int i = end - 1; i >= start; i--) {
            lines.remove(i);
        }
        lines.addAll(start, replacement);
    }

    private static void replaceFirstScalar(List<String> lines, String needle, String replacement) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().equals(needle.trim())) {
                lines.set(i, replacement);
                return;
            }
        }
    }

    private static void replaceSecret(List<String> lines, String value) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().startsWith("secret:") && lines.get(i).startsWith("  ")) {
                lines.set(i, "  secret: " + yamlString(value));
                return;
            }
        }
    }

    private static void replaceDatabase(List<String> lines, String type, String file, String host, int port,
                                       String name, String user, String pass) {
        int idx = indexOfTopLevel(lines, "database:");
        if (idx < 0) return;
        int end = lines.size();
        for (int i = idx + 1; i < lines.size(); i++) {
            if (!lines.get(i).isEmpty() && !lines.get(i).startsWith(" ") && !lines.get(i).startsWith("#")) {
                end = i;
                break;
            }
        }
        List<String> block = new ArrayList<>();
        block.add("database:");
        block.add("  type: " + type);
        block.add("  file: " + yamlString(file));
        block.add("  host: " + yamlString(host));
        block.add("  port: " + port);
        block.add("  name: " + yamlString(name));
        block.add("  user: " + yamlString(user));
        block.add("  password: " + yamlString(pass));
        replaceRange(lines, idx, end, block);
    }

    private static void replaceApi(List<String> lines, String token) {
        int idx = indexOfTopLevel(lines, "api:");
        if (idx < 0) return;
        int end = lines.size();
        for (int i = idx + 1; i < lines.size(); i++) {
            if (!lines.get(i).isEmpty() && !lines.get(i).startsWith(" ") && !lines.get(i).startsWith("#")) {
                end = i;
                break;
            }
        }
        List<String> block = new ArrayList<>();
        block.add("api:");
        block.add("  enabled: true");
        block.add("  host: \"127.0.0.1\"");
        block.add("  port: 8080");
        block.add("  token: " + yamlString(token));
        replaceRange(lines, idx, end, block);
    }

    private static void disableApi(List<String> lines) {
        int idx = indexOfTopLevel(lines, "api:");
        if (idx < 0) return;
        int end = lines.size();
        for (int i = idx + 1; i < lines.size(); i++) {
            if (!lines.get(i).isEmpty() && !lines.get(i).startsWith(" ") && !lines.get(i).startsWith("#")) {
                end = i;
                break;
            }
        }
        List<String> block = new ArrayList<>();
        block.add("api:");
        block.add("  enabled: false");
        block.add("  host: \"127.0.0.1\"");
        block.add("  port: 8080");
        block.add("  token: \"\"");
        replaceRange(lines, idx, end, block);
    }

    private static String askString(Scanner in, String prompt, String def) {
        System.out.print("  " + prompt + " " + DIM + "[" + def + "]" + RESET + ": ");
        String line = in.nextLine();
        if (line == null || line.trim().isEmpty()) return def;
        return line.trim();
    }

    private static int askInt(Scanner in, String prompt, int def, int min, int max) {
        while (true) {
            System.out.print("  " + prompt + " " + DIM + "[" + def + "]" + RESET + ": ");
            String line = in.nextLine();
            if (line == null || line.trim().isEmpty()) return def;
            try {
                int v = Integer.parseInt(line.trim());
                if (v < min || v > max) {
                    warn("Must be between " + min + " and " + max + ".");
                    continue;
                }
                return v;
            } catch (NumberFormatException e) {
                warn("Not a number.");
            }
        }
    }

    private static boolean askBool(Scanner in, String prompt, boolean def) {
        while (true) {
            System.out.print("  " + prompt + " " + DIM + "[" + (def ? "Y/n" : "y/N") + "]" + RESET + ": ");
            String line = in.nextLine();
            if (line == null || line.trim().isEmpty()) return def;
            String v = line.trim().toLowerCase();
            if (v.equals("y") || v.equals("yes") || v.equals("true")) return true;
            if (v.equals("n") || v.equals("no") || v.equals("false")) return false;
            warn("Please answer y or n.");
        }
    }

    private static String askChoice(Scanner in, String prompt, List<String> choices, String def) {
        while (true) {
            System.out.print("  " + prompt + " " + DIM + choices + " [" + def + "]" + RESET + ": ");
            String line = in.nextLine();
            if (line == null || line.trim().isEmpty()) return def;
            String v = line.trim().toLowerCase();
            for (String c : choices) {
                if (c.equalsIgnoreCase(v)) return c;
            }
            warn("Choose one of " + choices + ".");
        }
    }

    private static String yamlString(String value) {
        if (value == null) return "\"\"";
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private record ServerSpec(String name, String address, boolean restricted) {
    }
}