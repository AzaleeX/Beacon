package org.pnx.beacon.proxy.config;

import org.pnx.beacon.api.server.ServerInfo;
import org.pnx.beacon.api.server.ServerStatus;
import org.pnx.beacon.api.server.ServerTransport;
import org.pnx.beacon.proxy.VersionInfo;
import org.pnx.beacon.proxy.console.ConsoleStyle;
import org.pnx.beacon.proxy.server.ServerPinger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * First-start setup: a few questions in the terminal, then a commented config.yml. Every answer can be
 * revised before anything is written; at any question {@code <} goes back, {@code ?} explains and
 * {@code q} quits without writing.
 */
public final class SetupWizard {

    private static final Logger LOGGER = LoggerFactory.getLogger(SetupWizard.class);
    private static final Pattern SERVER_NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*m");
    private static final int WIDTH = 64;
    private static final Duration DETECT_TIMEOUT = Duration.ofMillis(1500);
    private static final String[] STEPS = {"Network", "Servers", "Security", "Storage", "REST API", "Review"};

    /** Thrown by a prompt when the answer is {@code <}: the current step is left for the previous one. */
    static final class Back extends RuntimeException {
        Back() {
            super(null, null, false, false);
        }
    }

    /** Thrown by a prompt on {@code q} or the end of the input: nothing is written. */
    static final class Quit extends RuntimeException {
        Quit() {
            super(null, null, false, false);
        }
    }

    /** Symbols drawn; old Windows consoles (code page 850) lack most of the nicer ones. */
    record Glyphs(String logo, String done, String todo, String arrow, String ok, String bad, String star,
                  String mark, String top, String bottom, String dots) {
        static final Glyphs UNICODE = new Glyphs("◆", "●", "○", "›", "✓", "✗", "★", "◂", "╭─", "╰", "…");
        /** What code pages 437 and 850 can show. */
        static final Glyphs BASIC = new Glyphs("■", "■", "·", "»", "■", "x", "*", "<", "┌─", "└", "...");
        static final Glyphs ASCII = new Glyphs("*", "*", "-", ">", "+", "x", "*", "<", "+-", "+", "...");

        /** The nicest set {@code charset} can print whole. */
        static Glyphs of(java.nio.charset.Charset charset) {
            java.nio.charset.CharsetEncoder encoder = charset.newEncoder();
            if (encoder.canEncode("◆●○›✓✗★◂╭╰…─│")) {
                return UNICODE;
            }
            return encoder.canEncode("■·»┌└─│") ? BASIC : ASCII;
        }
    }

    private final BufferedReader in;
    private final PrintStream out;
    private final Console console;
    private final boolean color;
    /** Finds out how a server speaks; null in tests, where nothing is reachable. */
    private final Function<String, Detected> detector;

    /** What a server answered at its address: the transport, or null when nothing answered. */
    record Detected(ServerTransport transport, ServerStatus status) {
    }

    SetupWizard(BufferedReader in, PrintStream out, Console console, boolean color, Function<String, Detected> detector) {
        this.in = in;
        this.out = out;
        this.console = console;
        this.color = color;
        this.detector = detector;
        this.g = Glyphs.of(out.charset());
    }

    private final Glyphs g;

    public static boolean runIfNeeded(Path dataDirectory, Path configFile) {
        return runIfNeeded(dataDirectory, configFile, false);
    }

    /**
     * Runs the wizard when there is no config yet (or when {@code forced}) and a person is at the terminal.
     *
     * @return whether a config.yml was written
     */
    public static boolean runIfNeeded(Path dataDirectory, Path configFile, boolean forced) {
        if (!forced && Files.exists(configFile)) {
            return false;
        }
        Console console = System.console();
        if (console == null || !console.isTerminal()) {
            // No terminal (a service, Docker without -it, piped input): the default config is written and used.
            return false;
        }
        boolean color = System.getenv("NO_COLOR") == null && !"dumb".equals(System.getenv("TERM"));
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, console.charset()));
            SetupWizard wizard = new SetupWizard(reader, System.out, console, color, detector(executor));
            return wizard.run(configFile);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Setup wizard failed: {}; starting with the default config", e.toString());
            return false;
        } finally {
            executor.shutdownNow();
        }
    }

    /** Pings an address over RakNet and NetherNet at once, and tells which one answered. */
    static Function<String, Detected> detector(ExecutorService executor) {
        ServerPinger pinger = new ServerPinger(executor);
        return address -> {
            InetSocketAddress target = parseAddress(address);
            if (target == null) {
                return new Detected(null, null);
            }
            CompletableFuture<ServerStatus> rak = pinger.ping(new ServerInfo("setup", target, false, ServerTransport.RAKNET), DETECT_TIMEOUT);
            CompletableFuture<ServerStatus> nether = pinger.ping(new ServerInfo("setup", target, false, ServerTransport.NETHERNET), DETECT_TIMEOUT);
            ServerStatus rakStatus = rak.join();
            ServerStatus netherStatus = nether.join();
            if (netherStatus.state() == ServerStatus.State.ONLINE) {
                return new Detected(ServerTransport.NETHERNET, netherStatus);
            }
            if (rakStatus.state() == ServerStatus.State.ONLINE) {
                return new Detected(ServerTransport.RAKNET, rakStatus);
            }
            return new Detected(null, null);
        };
    }

    /** Asks every step, then writes the config. Returns false when the person quit. */
    boolean run(Path configFile) throws IOException {
        SetupAnswers answers = new SetupAnswers();
        boolean existing = Files.exists(configFile);
        int step = 0;
        // Set once the review was reached: a step changed from there leads straight back to it.
        boolean reviewed = false;
        try {
            while (true) {
                try {
                    switch (step) {
                        case 0 -> network(answers);
                        case 1 -> servers(answers);
                        case 2 -> security(answers);
                        case 3 -> storage(answers);
                        case 4 -> api(answers);
                        default -> {
                            reviewed = true;
                            int edit = review(answers, existing);
                            if (edit < 0) {
                                write(configFile, answers, existing);
                                return true;
                            }
                            step = edit;
                            continue;
                        }
                    }
                    step = reviewed ? STEPS.length - 1 : step + 1;
                } catch (Back back) {
                    step = Math.max(0, step - 1);
                }
            }
        } catch (Quit quit) {
            out.println();
            out.println(paint("  " + "Setup cancelled: nothing was written.", "33"));
            out.println();
            return false;
        }
    }

    // ----------------------------------------------------------------------------------------------------
    // Steps

    private void network(SetupAnswers a) {
        header(0, "Where players connect, and what they see in their server list.");
        a.port = number("Port players connect to", "The UDP port of the proxy (and TCP for NetherNet). Open both in "
                + "your firewall and forward them on your router.", a.port, 1, 65535);
        a.motd = text("Server name in the list", "Shown in the players' server list. Colors with § codes, e.g. "
                + "§bBlue §7Gray. Placeholders: {online}, {max}, {version}.", a.motd, value -> null);
        note("Preview  " + motd(a.motd));
        a.maxPlayers = number("Maximum players", "Players allowed on the whole network at once.", a.maxPlayers, 1, 1_000_000);
    }

    private void servers(SetupAnswers a) {
        header(1, "The servers behind the proxy. The first one is where players arrive.");
        if (a.serversEntered) {
            listServers(a);
            if (yesNo("Keep these servers", "Answer n to enter the list again.", true)) {
                a.firstServer = firstServer(a);
                return;
            }
        }
        List<SetupAnswers.Server> list = new ArrayList<>();
        while (true) {
            out.println();
            out.println(paint("  Server " + (list.size() + 1), "1"));
            String defaultName = list.isEmpty() ? "lobby" : list.size() == 1 ? "games" : "server" + (list.size() + 1);
            String name = text("Name", "Lower case letters, digits, - and _. Players type it in /server.", defaultName,
                    value -> {
                        String v = value.toLowerCase(Locale.ROOT);
                        if (!SERVER_NAME.matcher(v).matches()) {
                            return "Use lower case letters, digits, - and _ (up to 32), starting with a letter or digit.";
                        }
                        return list.stream().anyMatch(s -> s.name().equals(v)) ? "There is already a server named " + v + "." : null;
                    }).toLowerCase(Locale.ROOT);
            int nextPort = 19133 + list.size();
            String address = text("Address", "host:port of the PowerNukkitX server, as the proxy reaches it. Give the "
                    + "server another port than the proxy's.", "127.0.0.1:" + nextPort, value -> addressError(value, a.port));
            String transport = detect(address);
            boolean restricted = yesNo("Restricted", "Only players with the permission beacon.server." + name
                    + " may join it (staff servers...).", false);
            list.add(new SetupAnswers.Server(name, address, restricted, transport));
            if (!yesNo("Add another server", null, false)) {
                break;
            }
        }
        a.servers.clear();
        a.servers.addAll(list);
        a.serversEntered = true;
        a.firstServer = firstServer(a);
    }

    private String detect(String address) {
        if (detector == null) {
            return choice("Transport", "How the proxy speaks to it: raknet works with every server software; nethernet "
                    + "is WebRTC, for servers that only speak it.", List.of(
                    new Option("raknet", "RakNet", "every server software"),
                    new Option("nethernet", "NetherNet", "WebRTC, recent PowerNukkitX and BDS")), "raknet");
        }
        out.print(paint("    " + g.dots() + " checking " + address, "2"));
        out.flush();
        Detected found = detector.apply(address);
        out.print("\r" + " ".repeat(WIDTH) + "\r");
        if (found.transport() != null) {
            ServerStatus status = found.status();
            String players = status.onlinePlayers() >= 0 ? " · " + status.onlinePlayers() + "/" + status.maxPlayers() + " players" : "";
            out.println(paint("    " + g.ok() + " ", "32") + "Answers over " + label(found.transport()) + " in " + status.latencyMillis()
                    + " ms" + players);
            return found.transport().configName();
        }
        out.println(paint("    ! ", "33") + "No answer there yet (server not started?). Pick its transport:");
        return choice("Transport", "raknet works with every server software; nethernet is WebRTC, for servers that "
                + "only speak it (recent PowerNukkitX builds).", List.of(
                new Option("raknet", "RakNet", "every server software"),
                new Option("nethernet", "NetherNet", "WebRTC, recent PowerNukkitX and BDS")), "raknet");
    }

    private String firstServer(SetupAnswers a) {
        if (a.servers.size() == 1) {
            return a.servers.getFirst().name();
        }
        List<Option> options = a.servers.stream()
                .map(s -> new Option(s.name(), s.name(), s.address())).toList();
        String current = a.servers.stream().anyMatch(s -> s.name().equals(a.firstServer)) ? a.firstServer : a.servers.getFirst().name();
        return choice("Where players arrive", "The server a player joins first. Others are reached with /server.",
                options, current);
    }

    private void security(SetupAnswers a) {
        header(2, "Who may join, and how your servers trust the proxy.");
        a.onlineMode = yesNo("Verify players with Xbox Live", "Keep it on: without it anyone can join under any name. "
                + "Only turn it off for an offline LAN test.", a.onlineMode);
        if (!a.onlineMode) {
            note(paint("! Anyone can then join as anyone, operators included.", "33"));
        }
        a.forwarding = choice("Identity forwarding", "How your servers learn the player's identity and real IP.", List.of(
                new Option("beacon", "Beacon", "signed; needs the Beacon-PNX plugin (recommended)"),
                new Option("waterdog", "Waterdog", "WaterdogPE claims, not signed: firewall your servers"),
                new Option("none", "None", "servers see the proxy's IP")), a.forwarding);
    }

    private void storage(SetupAnswers a) {
        header(3, "Where accounts (/seen, 2FA) and bans are kept.");
        a.database = choice("Storage", "Files need nothing. A database is faster with many players; MySQL can be shared.",
                List.of(new Option("none", "Files", "JSON files next to Beacon"),
                        new Option("sqlite", "SQLite", "one local database file"),
                        new Option("mysql", "MySQL", "a MySQL or MariaDB server")), a.database);
        if (a.database.equals("sqlite")) {
            a.databaseFile = text("Database file", "Relative to Beacon's folder.", a.databaseFile,
                    value -> value.isBlank() ? "Give a file name." : null);
        } else if (a.database.equals("mysql")) {
            a.databaseHost = text("Host", null, a.databaseHost, value -> value.isBlank() ? "Give a host." : null);
            a.databasePort = number("Port", null, a.databasePort, 1, 65535);
            a.databaseName = text("Database", "The schema must exist already.", a.databaseName,
                    value -> value.isBlank() ? "Give a database name." : null);
            a.databaseUser = text("User", null, a.databaseUser, value -> value.isBlank() ? "Give a user." : null);
            a.databasePassword = password("Password", a.databasePassword);
        }
    }

    private void api(SetupAnswers a) {
        header(4, "HTTP API and WebSocket events for panels, bots and Prometheus.");
        a.api = yesNo("Enable the REST API", "Listens on 127.0.0.1 only, with a token generated for you.", a.api);
        if (a.api) {
            a.apiPort = number("API port", "TCP, on 127.0.0.1.", a.apiPort, 1, 65535);
        }
    }

    /** Shows every answer. Returns the step to change, or -1 to write. */
    private int review(SetupAnswers a, boolean existing) {
        header(5, "Check everything once more.");
        out.println(paint("  " + g.top() + " ", "2") + paint("Your network", "1"));
        row("1", "Network", "port " + a.port + " · up to " + a.maxPlayers + " players");
        row("", "", motd(a.motd));
        for (int i = 0; i < a.servers.size(); i++) {
            SetupAnswers.Server s = a.servers.get(i);
            row(i == 0 ? "2" : "", i == 0 ? "Servers" : "", paint(s.name(), "1") + "  " + s.address() + "  " + paint(s.transport(), "36")
                    + (s.restricted() ? paint("  restricted", "33") : "") + (s.name().equals(a.firstServer) ? paint("  " + g.star() + " arrival", "32") : ""));
        }
        row("3", "Security", (a.onlineMode ? "Xbox Live verified" : paint("not verified", "33")) + " · forwarding " + a.forwarding);
        row("4", "Storage", switch (a.database) {
            case "sqlite" -> "SQLite  " + a.databaseFile;
            case "mysql" -> "MySQL  " + a.databaseUser + "@" + a.databaseHost + ":" + a.databasePort + "/" + a.databaseName;
            default -> "files";
        });
        row("5", "REST API", a.api ? "on · http://127.0.0.1:" + a.apiPort + "/api" : "off");
        out.println(paint("  " + g.bottom(), "2"));
        out.println();
        out.println(paint("  Enter", "1") + " write config.yml" + (existing ? paint(" (the current one is kept as config.yml.bak)", "2") : "")
                + "   " + paint("1-5", "1") + " change a step   " + paint("q", "1") + " quit");
        while (true) {
            String answer = read(paint("  " + g.arrow() + " ", "36"));
            if (answer.isEmpty()) {
                return -1;
            }
            if (answer.length() == 1 && answer.charAt(0) >= '1' && answer.charAt(0) <= '5') {
                return answer.charAt(0) - '1';
            }
            error("Press Enter to write, a number from 1 to 5 to change a step, or q to quit.");
        }
    }

    private void write(Path configFile, SetupAnswers a, boolean existing) throws IOException {
        String content = ConfigWriter.render(a, ConfigLoader.withSecrets(ConfigLoader.defaultTemplate()));
        BeaconConfig parsed;
        try {
            parsed = ConfigLoader.parse(new StringReader(content), "config.yml");
        } catch (ConfigException e) {
            // Never leave a config that cannot start: the answers passed every check, so this is a bug.
            throw new IOException("the generated config is invalid: " + e.getMessage(), e);
        }
        Path absolute = configFile.toAbsolutePath();
        if (existing) {
            Files.copy(absolute, absolute.resolveSibling(absolute.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
        }
        Path temp = absolute.resolveSibling(absolute.getFileName() + ".tmp");
        Files.writeString(temp, content, StandardCharsets.UTF_8);
        try {
            Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
        }

        clear();
        out.println();
        out.println(paint("  " + g.ok() + " ", "32;1") + paint("config.yml written", "1") + paint("  " + absolute, "2"));
        out.println();
        out.println(paint("  Next steps", "1"));
        int n = 1;
        if (a.forwarding.equals("beacon")) {
            out.println("  " + paint(n++ + ".", "36") + " Put Beacon-PNX in the plugins folder of every server, with this secret");
            out.println("     in its config.yml (also in Beacon's, under forwarding.secret):");
            out.println("     " + paint(parsed.forwarding().secret(), "33"));
        }
        out.println("  " + paint(n++ + ".", "36") + " Start your servers on the addresses above, then players join "
                + paint("<this machine>:" + a.port, "1") + ".");
        if (a.api) {
            out.println("  " + paint(n++ + ".", "36") + " API token (Authorization: Bearer ...): " + paint(parsed.api().token(), "33"));
        }
        out.println("  " + paint(n + ".", "36") + " Everything else is in config.yml, commented. Run the wizard again with "
                + paint("--setup", "1") + ".");
        out.println();
        out.println(paint("  Starting Beacon" + g.dots(), "2"));
        out.println();
    }

    // ----------------------------------------------------------------------------------------------------
    // Prompts

    record Option(String key, String title, String description) {
    }

    private String text(String label, String help, String def, Function<String, String> validator) {
        while (true) {
            String answer = ask(label, help, def);
            String value = answer.isEmpty() ? def : answer;
            String problem = validator.apply(value);
            if (problem == null) {
                return value;
            }
            error(problem);
        }
    }

    private int number(String label, String help, int def, int min, int max) {
        while (true) {
            String answer = ask(label, help, Integer.toString(def));
            if (answer.isEmpty()) {
                return def;
            }
            try {
                int value = Integer.parseInt(answer.replace("_", "").replace(" ", ""));
                if (value >= min && value <= max) {
                    return value;
                }
                error("Give a number from " + min + " to " + max + ".");
            } catch (NumberFormatException e) {
                error("Give a number, like " + def + ".");
            }
        }
    }

    private boolean yesNo(String label, String help, boolean def) {
        while (true) {
            String answer = ask(label, help, def ? "Y/n" : "y/N").toLowerCase(Locale.ROOT);
            switch (answer) {
                case "" -> {
                    return def;
                }
                case "y", "yes", "o", "oui", "true" -> {
                    return true;
                }
                case "n", "no", "non", "false" -> {
                    return false;
                }
                default -> error("Answer y or n.");
            }
        }
    }

    private String choice(String label, String help, List<Option> options, String def) {
        int width = options.stream().mapToInt(o -> o.title().length()).max().orElse(0);
        for (int i = 0; i < options.size(); i++) {
            Option o = options.get(i);
            boolean current = o.key().equals(def);
            out.println("    " + paint((i + 1) + "", current ? "36;1" : "2") + "  "
                    + paint(pad(o.title(), width), current ? "1" : "0") + "  " + paint(o.description(), "2")
                    + (current ? paint("  " + g.mark(), "36") : ""));
        }
        while (true) {
            String answer = ask(label, help, def).toLowerCase(Locale.ROOT);
            if (answer.isEmpty()) {
                return def;
            }
            for (int i = 0; i < options.size(); i++) {
                Option o = options.get(i);
                if (answer.equals(Integer.toString(i + 1)) || answer.equals(o.key()) || answer.equals(o.title().toLowerCase(Locale.ROOT))) {
                    return o.key();
                }
            }
            error("Pick 1 to " + options.size() + ", or a name from the list.");
        }
    }

    private String password(String label, String def) {
        if (console == null) {
            String answer = ask(label, null, def.isEmpty() ? "none" : "kept");
            return answer.isEmpty() ? def : answer;
        }
        out.print(prompt(label, def.isEmpty() ? "none" : "kept"));
        out.flush();
        char[] typed = console.readPassword();
        if (typed == null) {
            throw new Quit();
        }
        return typed.length == 0 ? def : new String(typed);
    }

    /** Asks once; handles {@code <}, {@code q} and {@code ?}, and returns the trimmed answer. */
    private String ask(String label, String help, String def) {
        while (true) {
            String answer = read(prompt(label, def));
            switch (answer) {
                case "<", "back" -> throw new Back();
                case "q", "quit", "exit" -> throw new Quit();
                case "?", "help" -> note(help == null ? "Press Enter to keep " + def + "." : help);
                default -> {
                    return answer;
                }
            }
        }
    }

    private String prompt(String label, String def) {
        return paint("  ? ", "36;1") + paint(label, "1") + (def == null || def.isEmpty() ? "" : paint(" (" + def + ")", "2"))
                + paint(" " + g.arrow() + " ", "36");
    }

    private String read(String prompt) {
        out.print(prompt);
        out.flush();
        try {
            String line = in.readLine();
            if (line == null) {
                throw new Quit();
            }
            return line.strip();
        } catch (IOException e) {
            throw new Quit();
        }
    }

    // ----------------------------------------------------------------------------------------------------
    // Drawing

    private void header(int step, String subtitle) {
        clear();
        String version = VersionInfo.current().version();
        String title = paint("  " + g.logo() + " ", "36;1") + paint("Beacon setup", "1");
        out.println();
        out.println(title + " ".repeat(Math.max(1, WIDTH - visible(title).length() - version.length())) + paint(version, "2"));
        out.println(paint("  " + (g == Glyphs.ASCII ? "-" : "─").repeat(WIDTH - 2), "2"));
        StringBuilder bar = new StringBuilder("  ");
        for (int i = 0; i < STEPS.length; i++) {
            bar.append(i < step ? paint(g.done(), "32") : i == step ? paint(g.done(), "36;1") : paint(g.todo(), "2"));
            if (i < STEPS.length - 1) {
                bar.append(paint(g == Glyphs.ASCII ? "--" : "──", i < step ? "32" : "2"));
            }
        }
        out.println(bar + "   " + paint((step + 1) + "/" + STEPS.length, "2") + "  " + paint(STEPS[step], "1"));
        out.println();
        out.println("  " + subtitle);
        if (step < STEPS.length - 1) {
            out.println(paint("  Enter keeps the value in ( )  ·  ? explains  ·  < goes back  ·  q quits", "2"));
        }
        out.println();
    }

    private void row(String number, String name, String value) {
        out.println(paint(g == Glyphs.ASCII ? "  | " : "  │ ", "2") + paint(pad(number, 2), "36") + paint(pad(name, 10), "1") + " " + value);
    }

    private void listServers(SetupAnswers a) {
        for (SetupAnswers.Server s : a.servers) {
            out.println("    " + paint(s.name(), "1") + "  " + s.address() + "  " + paint(s.transport(), "36")
                    + (s.restricted() ? paint("  restricted", "33") : ""));
        }
        out.println();
    }

    private void note(String text) {
        out.println(paint("    ", "2") + paint(text, "2"));
    }

    private void error(String text) {
        out.println(paint("    " + g.bad() + " ", "31") + text);
    }

    private void clear() {
        if (color) {
            out.print("\u001B[2J\u001B[H");
        }
    }

    private String motd(String motd) {
        return color ? ConsoleStyle.toAnsi(motd + "§r") : ConsoleStyle.strip(motd);
    }

    private String paint(String text, String code) {
        return color && !"0".equals(code) ? "\u001B[" + code + "m" + text + "\u001B[0m" : text;
    }

    private static String visible(String text) {
        return ANSI.matcher(text).replaceAll("");
    }

    private static String pad(String text, int width) {
        return text.length() >= width ? text : text + " ".repeat(width - text.length());
    }

    private static String label(ServerTransport transport) {
        return transport == ServerTransport.NETHERNET ? "NetherNet" : "RakNet";
    }

    // ----------------------------------------------------------------------------------------------------
    // Validation

    /** Parses host:port; null when it is not one. */
    static InetSocketAddress parseAddress(String value) {
        int colon = value.lastIndexOf(':');
        if (colon <= 0 || colon == value.length() - 1) {
            return null;
        }
        String host = value.substring(0, colon).replace("[", "").replace("]", "");
        try {
            int port = Integer.parseInt(value.substring(colon + 1));
            if (port < 1 || port > 65535 || host.isBlank() || host.contains(" ")) {
                return null;
            }
            return new InetSocketAddress(host, port);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Why {@code value} cannot be a server's address, or null. */
    static String addressError(String value, int proxyPort) {
        InetSocketAddress address = parseAddress(value);
        if (address == null) {
            return "Write it host:port, like 127.0.0.1:19133.";
        }
        if (address.getPort() == proxyPort && (address.isUnresolved() || address.getAddress().isLoopbackAddress()
                || address.getAddress().isAnyLocalAddress())) {
            return "Port " + proxyPort + " is the proxy's own: give the server another one, like " + (proxyPort + 1) + ".";
        }
        return null;
    }
}
