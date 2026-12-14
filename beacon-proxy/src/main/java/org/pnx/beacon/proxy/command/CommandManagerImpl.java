package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.Command;
import org.pnx.beacon.api.command.CommandManager;
import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.api.plugin.BeaconPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;

public final class CommandManagerImpl implements CommandManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(CommandManagerImpl.class);

    private record Registration(BeaconPlugin owner, String name, Command command, List<String> labels) {
    }

    private final Map<String, Registration> byLabel = new TreeMap<>();
    /**
     * What the readers see, rebuilt on each (rare) change: every command a player types and every command
     * list a server sends (a few per switch) look commands up, from every network thread at once.
     */
    private volatile Map<String, Registration> lookup = Map.of();
    private volatile List<Entry> entries = List.of();
    private final Supplier<String> noPermissionMessage;
    /** Players online on this proxy, for the target selectors of player arguments. */
    private volatile Supplier<java.util.Collection<? extends org.pnx.beacon.api.player.Player>> online = List::of;

    public CommandManagerImpl(Supplier<String> noPermissionMessage) {
        this.noPermissionMessage = noPermissionMessage;
    }

    @Override
    public synchronized void register(BeaconPlugin plugin, String name, Command command, String... aliases) {
        Objects.requireNonNull(command, "command");
        List<String> labels = new ArrayList<>();
        labels.add(normalize(name));
        for (String alias : aliases) {
            String label = normalize(alias);
            if (!labels.contains(label)) {
                labels.add(label);
            }
        }
        for (String label : labels) {
            if (byLabel.containsKey(label)) {
                throw new IllegalArgumentException("command /" + label + " is already registered");
            }
        }
        Registration registration = new Registration(plugin, labels.getFirst(), command, List.copyOf(labels));
        labels.forEach(label -> byLabel.put(label, registration));
        changed();
    }

    /** Publishes the registrations to readers; under the lock. */
    private void changed() {
        lookup = Map.copyOf(byLabel);
        Map<String, Entry> sorted = new TreeMap<>();
        byLabel.values().forEach(registration -> sorted.putIfAbsent(registration.name(), new Entry(
                registration.name(), registration.command(), registration.labels().subList(1, registration.labels().size()))));
        entries = List.copyOf(sorted.values());
    }

    private static String normalize(String label) {
        String normalized = Objects.requireNonNull(label, "label").trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.contains(" ")) {
            throw new IllegalArgumentException("invalid command name '" + label + "'");
        }
        return normalized;
    }

    @Override
    public synchronized void unregister(String name) {
        Registration registration = byLabel.get(name.toLowerCase(Locale.ROOT));
        if (registration != null) {
            registration.labels().forEach(byLabel::remove);
            changed();
        }
    }

    @Override
    public synchronized void unregisterAll(BeaconPlugin plugin) {
        if (byLabel.values().removeIf(registration -> registration.owner() == plugin && plugin != null)) {
            changed();
        }
    }

    @Override
    public Optional<Command> getCommand(String name) {
        return Optional.ofNullable(lookup.get(name.toLowerCase(Locale.ROOT))).map(Registration::command);
    }

    @Override
    public Map<String, Command> getCommands() {
        Map<String, Command> commands = new TreeMap<>();
        lookup.values().forEach(registration -> commands.put(registration.name(), registration.command()));
        return commands;
    }

    /** A registered command with its name and aliases. */
    public record Entry(String name, Command command, List<String> aliases) {
    }

    /** Every registered command once, in name order. */
    public List<Entry> entries() {
        return entries;
    }

    /** Where {@code @a}, {@code @e} and {@code @r} find the online players. */
    public void onlinePlayers(Supplier<java.util.Collection<? extends org.pnx.beacon.api.player.Player>> online) {
        this.online = Objects.requireNonNull(online);
    }

    @Override
    public boolean execute(CommandSource source, String commandLine) {
        String line = commandLine.trim();
        if (line.startsWith("/")) {
            line = line.substring(1);
        }
        if (line.isEmpty()) {
            return false;
        }
        String[] parts = line.split("\\s+");
        Optional<Command> command = getCommand(parts[0]);
        if (command.isEmpty()) {
            return false;
        }
        String permission = command.get().permission();
        if (permission != null && !source.hasPermission(permission)) {
            source.sendMessage(noPermissionMessage.get());
            return true;
        }
        try {
            String[] args = Arrays.copyOfRange(parts, 1, parts.length);
            if (source instanceof org.pnx.beacon.api.player.Player player && line.indexOf('@') >= 0) {
                for (String[] run : Selectors.expand(command.get().usage(), args, player, online.get(),
                        java.util.concurrent.ThreadLocalRandom.current())) {
                    command.get().execute(source, run);
                }
            } else {
                command.get().execute(source, args);
            }
        } catch (Throwable t) {
            LOGGER.error("Command '{}' run by {} failed", line, source.getName(), t);
            source.sendMessage("§cAn internal error occurred while running this command.");
        }
        return true;
    }
}
