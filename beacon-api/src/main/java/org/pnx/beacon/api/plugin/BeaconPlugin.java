package org.pnx.beacon.api.plugin;

import org.pnx.beacon.api.ProxyServer;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Base class of every Beacon plugin. The class named {@code main} in {@code beacon-plugin.yml} must extend
 * it and have a public no-argument constructor.
 */
public abstract class BeaconPlugin {

    private ProxyServer proxy;
    private PluginDescription description;
    private Path dataDirectory;
    private Logger logger;

    /** Called by the proxy right after construction. */
    public final void init(ProxyServer proxy, PluginDescription description, Path dataDirectory, Logger logger) {
        if (this.proxy != null) {
            throw new IllegalStateException("plugin " + description.id() + " is already initialised");
        }
        this.proxy = Objects.requireNonNull(proxy);
        this.description = Objects.requireNonNull(description);
        this.dataDirectory = Objects.requireNonNull(dataDirectory);
        this.logger = Objects.requireNonNull(logger);
    }

    /** Called once every plugin is constructed, in dependency order. */
    public void onLoad() {
    }

    /** Called when the plugin should start working. Register listeners and commands here. */
    public void onEnable() {
    }

    /** Called when the proxy stops. Listeners, commands and tasks are removed automatically afterwards. */
    public void onDisable() {
    }

    public final ProxyServer getProxy() {
        return proxy;
    }

    public final PluginDescription getDescription() {
        return description;
    }

    /** {@code plugins/<id>/}, created on demand by the plugin. */
    public final Path getDataDirectory() {
        return dataDirectory;
    }

    public final Logger getLogger() {
        return logger;
    }
}
