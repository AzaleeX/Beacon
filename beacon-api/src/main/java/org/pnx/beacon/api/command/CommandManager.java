package org.pnx.beacon.api.command;

import org.pnx.beacon.api.plugin.BeaconPlugin;

import java.util.Map;
import java.util.Optional;

public interface CommandManager {

    /**
     * Registers a command under a name and aliases, all case-insensitive.
     *
     * @param plugin owner, or {@code null} for built-in commands
     * @throws IllegalArgumentException if a name is already taken
     */
    void register(BeaconPlugin plugin, String name, Command command, String... aliases);

    void unregister(String name);

    void unregisterAll(BeaconPlugin plugin);

    Optional<Command> getCommand(String name);

    /** Registered primary names to their commands. */
    Map<String, Command> getCommands();

    /**
     * Runs a command line (without the leading slash).
     *
     * @return {@code false} when no command with that name exists
     */
    boolean execute(CommandSource source, String commandLine);
}
