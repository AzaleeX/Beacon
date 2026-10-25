package org.pnx.beacon.api.command;

/**
 * Something that can run commands: the console or a player.
 */
public interface CommandSource {

    String getName();

    void sendMessage(String message);

    boolean hasPermission(String permission);
}
