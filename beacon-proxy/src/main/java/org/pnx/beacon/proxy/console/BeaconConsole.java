package org.pnx.beacon.proxy.console;

import net.minecrell.terminalconsole.TerminalConsoleAppender;
import org.jline.reader.Candidate;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.UserInterruptException;
import org.jline.terminal.Terminal;
import org.pnx.beacon.proxy.BeaconProxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/**
 * Interactive console with history and completion.
 * <p>
 * The end of standard input does not stop the proxy: a service started with no input (systemd, Docker
 * without {@code -i}) must keep running. Only Ctrl+C in a terminal and the {@code end} command stop it.
 */
public final class BeaconConsole {

    private static final Logger LOGGER = LoggerFactory.getLogger(BeaconConsole.class);

    private final Supplier<BeaconProxy> proxy;

    /** @param proxy the running proxy; it changes when the proxy restarts */
    public BeaconConsole(Supplier<BeaconProxy> proxy) {
        this.proxy = proxy;
    }

    /** Reads commands until input ends. Stopping the process ends it too. */
    public void start() {
        Terminal terminal = TerminalConsoleAppender.getTerminal();
        if (terminal == null) {
            readPlain();
            return;
        }
        LineReader reader = LineReaderBuilder.builder()
                .appName("Beacon")
                .terminal(terminal)
                .completer((lineReader, line, candidates) -> {
                    BeaconProxy running = proxy.get();
                    if (line.wordIndex() == 0) {
                        running.getCommandManager().getCommands().keySet()
                                .forEach(name -> candidates.add(new Candidate(name)));
                    } else {
                        running.getPlayers().forEach(player -> candidates.add(new Candidate(player.getName())));
                        running.getServers().forEach(server -> candidates.add(new Candidate(server.getName())));
                    }
                })
                .build();
        reader.setOpt(LineReader.Option.DISABLE_EVENT_EXPANSION);
        reader.unsetOpt(LineReader.Option.INSERT_TAB);
        TerminalConsoleAppender.setReader(reader);
        try {
            while (true) {
                String line;
                try {
                    line = reader.readLine(ConsoleStyle.prompt(proxy.get().config().console()));
                } catch (EndOfFileException e) {
                    return;
                } catch (UserInterruptException e) {
                    proxy.get().shutdown("Interrupted from the console");
                    return;
                } catch (LinkageError e) {
                    // Classes are loaded on first use: a Beacon.jar replaced while running (a rebuild) loses
                    // them. Keep a working console rather than none.
                    LOGGER.warn("The console editor broke ({}); Beacon.jar was probably replaced while running. "
                            + "Commands still work, without completion.", e.toString());
                    TerminalConsoleAppender.setReader(null);
                    readPlain();
                    return;
                }
                run(line);
            }
        } finally {
            TerminalConsoleAppender.setReader(null);
        }
    }

    private void readPlain() {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                run(line);
            }
        } catch (IOException e) {
            LOGGER.debug("Console input closed", e);
        }
    }

    private void run(String line) {
        String command = line.trim();
        if (command.isEmpty()) {
            return;
        }
        BeaconProxy running = proxy.get();
        if (running.isShuttingDown()) {
            LOGGER.info("Beacon is stopping or restarting; try again in a moment.");
            return;
        }
        try {
            if (!running.getCommandManager().execute(running.getConsole(), command)) {
                LOGGER.info("Unknown command. Type \"help\" for the list of commands.");
            }
        } catch (Throwable t) {
            LOGGER.error("Console command failed", t);
        }
    }
}
