package org.pnx.beacon.proxy.console;

import net.minecrell.terminalconsole.TerminalConsoleAppender;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.AbstractConfiguration;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.jline.terminal.Terminal;
import org.pnx.beacon.proxy.config.BeaconConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Look of the console, from the {@code console} section of config.yml: line layout, level labels,
 * colours, banner and window title. § colour codes are turned into ANSI colours, or stripped when the
 * terminal cannot show them or colours are turned off.
 */
public final class ConsoleStyle {

    /** Logger whose lines are printed as they are, without the time and level prefix. */
    public static final String OUTPUT_LOGGER = "Output";
    private static final String CONSOLE_APPENDER = "Console";
    private static final String OUTPUT_APPENDER = "OutputConsole";
    private static final Pattern CODES = Pattern.compile("§[0-9a-fk-orA-FK-OR]");
    private static final Map<Character, String> ANSI = ansiCodes();

    private static final String[] BANNER = {
            "§b  ____                                ",
            "§b | __ )  ___  __ _  ___ ___  _ __     ",
            "§b |  _ \\ / _ \\/ _` |/ __/ _ \\| '_ \\    ",
            "§3 | |_) |  __/ (_| | (_| (_) | | | |   ",
            "§3 |____/ \\___|\\__,_|\\___\\___/|_| |_|   ",
    };

    private ConsoleStyle() {
    }

    // ------------------------------------------------------------------ log layout

    /** Applies the configured layout to the console appenders. Safe to call again after a reload. */
    public static void apply(BeaconConfig.Console console) {
        if (!(LogManager.getContext(false) instanceof LoggerContext context)) {
            return;
        }
        Configuration configuration = context.getConfiguration();
        replace(configuration, CONSOLE_APPENDER, pattern(console));
        replace(configuration, OUTPUT_APPENDER, console.colors() ? "%minecraftFormatting{%msg}%n" : "%minecraftFormatting{%msg}{strip}%n");
        context.updateLoggers();
    }

    /** Log4j pattern for the configured line layout. */
    static String pattern(BeaconConfig.Console console) {
        String body = console.format().replace("%", "%%")
                .replace("{time}", "%d{" + console.timeFormat() + "}")
                .replace("{level}", levelPattern(console.levels()))
                .replace("{logger}", "%c{1}")
                .replace("{thread}", "%t")
                .replace("{message}", "%msg");
        return console.colors()
                ? "%highlightError{%minecraftFormatting{" + body + "}%n%xEx}"
                : "%minecraftFormatting{" + body + "}{strip}%n%xEx";
    }

    private static String levelPattern(Map<String, String> levels) {
        List<String> pairs = new ArrayList<>();
        // Log4j trims the labels; a trailing reset keeps the padding that aligns them.
        levels.forEach((level, label) -> pairs.add(level + "=" + label.replaceAll("[,={}]", "") + "§r"));
        return "%level{" + String.join(", ", pairs) + "}";
    }

    private static void replace(Configuration configuration, String name, String pattern) {
        Appender old = configuration.getAppender(name);
        if (old == null || !(configuration instanceof AbstractConfiguration abstractConfiguration)) {
            return;
        }
        Set<LoggerConfig> users = Collections.newSetFromMap(new IdentityHashMap<>());
        configuration.getLoggers().values().stream()
                .filter(logger -> logger.getAppenders().containsKey(name))
                .forEach(users::add);
        if (configuration.getRootLogger().getAppenders().containsKey(name)) {
            users.add(configuration.getRootLogger());
        }
        PatternLayout layout = PatternLayout.newBuilder().setConfiguration(configuration).setPattern(pattern).build();
        Appender appender = TerminalConsoleAppender.createAppender(name, null, layout, true);
        appender.start();
        abstractConfiguration.removeAppender(name);
        configuration.addAppender(appender);
        users.forEach(logger -> logger.addAppender(appender, null, null));
    }

    // ------------------------------------------------------------------ banner, title, prompt

    /** Prints the logo and a summary line. */
    public static void printBanner(String version, String details) {
        Logger output = LoggerFactory.getLogger(OUTPUT_LOGGER);
        output.info("");
        for (String line : BANNER) {
            output.info(line);
        }
        output.info("§7   Bedrock proxy for PowerNukkitX §8· §fv" + version);
        output.info("§8   " + details);
        output.info("");
    }

    /** Sets the terminal window title, when the terminal supports it. */
    public static void setTitle(String title) {
        Terminal terminal = TerminalConsoleAppender.getTerminal();
        if (terminal == null || !TerminalConsoleAppender.isAnsiSupported()) {
            return;
        }
        terminal.writer().print("\u001B]0;" + strip(title).replaceAll("[\\u0000-\\u001F]", "") + "\u0007");
        terminal.writer().flush();
    }

    /** The prompt, coloured when the terminal and the config allow it. */
    public static String prompt(BeaconConfig.Console console) {
        return console.colors() && TerminalConsoleAppender.isAnsiSupported() ? toAnsi(console.prompt()) : strip(console.prompt());
    }

    // ------------------------------------------------------------------ § codes

    public static String strip(String text) {
        return CODES.matcher(text).replaceAll("");
    }

    /** Turns § codes into ANSI escape sequences, ending with a reset. */
    public static String toAnsi(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                String code = ANSI.get(Character.toLowerCase(text.charAt(i + 1)));
                if (code != null) {
                    out.append("\u001B[").append(code).append('m');
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.append("\u001B[0m").toString();
    }

    private static Map<Character, String> ansiCodes() {
        // Colours also reset bold/italic..., as in the game.
        return Map.ofEntries(
                Map.entry('0', "0;30"), Map.entry('1', "0;34"), Map.entry('2', "0;32"), Map.entry('3', "0;36"),
                Map.entry('4', "0;31"), Map.entry('5', "0;35"), Map.entry('6', "0;33"), Map.entry('7', "0;37"),
                Map.entry('8', "0;90"), Map.entry('9', "0;94"), Map.entry('a', "0;92"), Map.entry('b', "0;96"),
                Map.entry('c', "0;91"), Map.entry('d', "0;95"), Map.entry('e', "0;93"), Map.entry('f', "0;97"),
                Map.entry('k', "5"), Map.entry('l', "1"), Map.entry('m', "9"), Map.entry('n', "4"),
                Map.entry('o', "3"), Map.entry('r', "0"));
    }
}
