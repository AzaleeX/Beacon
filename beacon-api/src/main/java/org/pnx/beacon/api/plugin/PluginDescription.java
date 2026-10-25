package org.pnx.beacon.api.plugin;

import java.util.List;
import java.util.Objects;

/**
 * Contents of a plugin's {@code beacon-plugin.yml}.
 *
 * @param id          unique lowercase id, e.g. {@code my-plugin}
 * @param depends     ids of plugins that must load first
 * @param softDepends ids of plugins that load first when present
 */
public record PluginDescription(String id, String name, String version, String main, String description,
                                List<String> authors, List<String> depends, List<String> softDepends) {

    public PluginDescription {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(main, "main");
        description = description == null ? "" : description;
        authors = List.copyOf(authors);
        depends = List.copyOf(depends);
        softDepends = List.copyOf(softDepends);
    }
}
