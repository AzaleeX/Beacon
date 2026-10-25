package org.pnx.beacon.api.command;

import java.util.List;

/**
 * A proxy command. Players run it with {@code /name args}; the proxy handles it and the backend never
 * sees it.
 */
@FunctionalInterface
public interface Command {

    void execute(CommandSource source, String[] args);

    /** Permission needed to run the command, or {@code null} when everyone may run it. */
    default String permission() {
        return null;
    }

    default String description() {
        return "";
    }

    default String usage() {
        return "";
    }

    default List<String> suggest(CommandSource source, String[] args) {
        return List.of();
    }
}
