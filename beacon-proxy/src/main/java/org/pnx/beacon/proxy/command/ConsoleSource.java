package org.pnx.beacon.proxy.command;

import org.pnx.beacon.api.command.CommandSource;
import org.pnx.beacon.proxy.console.ConsoleStyle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The proxy console. It has every permission.
 */
public final class ConsoleSource implements CommandSource {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConsoleStyle.OUTPUT_LOGGER);

    @Override
    public String getName() {
        return "CONSOLE";
    }

    @Override
    public void sendMessage(String message) {
        for (String line : message.split("\n")) {
            LOGGER.info(line);
        }
    }

    @Override
    public boolean hasPermission(String permission) {
        return true;
    }
}
