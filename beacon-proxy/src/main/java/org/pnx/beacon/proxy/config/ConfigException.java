package org.pnx.beacon.proxy.config;

/**
 * The configuration file is missing, unreadable or contains invalid values.
 */
public final class ConfigException extends Exception {

    public ConfigException(String message) {
        super(message);
    }

    public ConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
