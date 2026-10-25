package org.pnx.beacon.api.plugin;

import java.util.Collection;
import java.util.Optional;

public interface PluginManager {

    Optional<BeaconPlugin> getPlugin(String id);

    Collection<BeaconPlugin> getPlugins();

    default boolean isLoaded(String id) {
        return getPlugin(id).isPresent();
    }
}
