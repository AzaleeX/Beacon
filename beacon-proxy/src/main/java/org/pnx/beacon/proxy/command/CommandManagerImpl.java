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
    private final Supplier<String> noPermissionMessage;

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
        }
    }

    @Override
    public synchronized void unregisterAll(BeaconPlugin plugin) {
        byLabel.values().removeIf(registration -> registration.owner() == plugin && plugin != null);
    }

    @Override
    public synchronized Optional<Command> getCommand(String name) {
        return Optional.ofNullable(byLabel.get(name.toLowerCase(Locale.ROOT))).map(Registration::command);
    }

    @Override
    public synchronized Map<String, Command> getCommands() {
        Map<String, Command> commands = new TreeMap<>();
        byLabel.values().forEach(registration -> commands.put(registration.name(), registration.command()));
        return commands;
    }

    /** A registered command with its name and aliases. */
    public record Entry(String name, Command command, List<String> aliases) {
    }

    /** Every registered command once, in name order. */
    public synchronized List<Entry> entries() {
        Map<String, Entry> entries = new TreeMap<>();
        byLabel.values().forEach(registration -> entries.putIfAbsent(registration.name(), new Entry(
                registration.name(), registration.command(), registration.labels().subList(1, registration.labels().size()))));
        return List.copyOf(entries.values());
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
            command.get().execute(source, Arrays.copyOfRange(parts, 1, parts.length));
        } catch (Throwable t) {
            LOGGER.error("Command '{}' run by {} failed", line, source.getName(), t);
            source.sendMessage("§cAn internal error occurred while running this command.");
        }
        return true;
    }
}
