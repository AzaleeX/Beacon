package org.pnx.beacon.proxy.plugin;

import org.pnx.beacon.api.ProxyServer;
import org.pnx.beacon.api.plugin.BeaconPlugin;
import org.pnx.beacon.api.plugin.PluginDescription;
import org.pnx.beacon.api.plugin.PluginManager;
import org.pnx.beacon.proxy.command.CommandManagerImpl;
import org.pnx.beacon.proxy.event.EventManagerImpl;
import org.pnx.beacon.proxy.scheduler.SchedulerImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/**
 * Loads plugins from {@code plugins/*.jar}, in dependency order, each in its own class loader that can
 * see the classes of the plugins it depends on.
 */
public final class PluginLoader implements PluginManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(PluginLoader.class);
    private static final String DESCRIPTOR = "beacon-plugin.yml";
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");

    private record Candidate(Path jar, PluginDescription description) {
    }

    private record Loaded(PluginDescription description, BeaconPlugin instance, PluginClassLoader loader) {
    }

    private final ProxyServer proxy;
    private final EventManagerImpl events;
    private final CommandManagerImpl commands;
    private final SchedulerImpl scheduler;
    private final Map<String, Loaded> plugins = new LinkedHashMap<>();

    public PluginLoader(ProxyServer proxy, EventManagerImpl events, CommandManagerImpl commands, SchedulerImpl scheduler) {
        this.proxy = proxy;
        this.events = events;
        this.commands = commands;
        this.scheduler = scheduler;
    }

    @Override
    public synchronized Optional<BeaconPlugin> getPlugin(String id) {
        return Optional.ofNullable(plugins.get(id.toLowerCase(Locale.ROOT))).map(Loaded::instance);
    }

    @Override
    public synchronized Collection<BeaconPlugin> getPlugins() {
        return plugins.values().stream().map(Loaded::instance).toList();
    }

    /** Discovers, constructs and calls {@code onLoad} on every plugin in {@code directory}. */
    public synchronized void loadAll(Path directory) throws IOException {
        Files.createDirectories(directory);
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        try (DirectoryStream<Path> jars = Files.newDirectoryStream(directory, "*.jar")) {
            for (Path jar : jars) {
                try {
                    PluginDescription description = readDescription(jar);
                    Candidate previous = candidates.putIfAbsent(description.id(), new Candidate(jar, description));
                    if (previous != null) {
                        LOGGER.error("Plugins {} and {} share the id '{}'; skipping {}", previous.jar().getFileName(),
                                jar.getFileName(), description.id(), jar.getFileName());
                    }
                } catch (Exception e) {
                    LOGGER.error("Cannot read plugin {}: {}", jar.getFileName(), e.getMessage());
                }
            }
        }

        for (Candidate candidate : sort(candidates)) {
            PluginDescription description = candidate.description();
            try {
                List<PluginClassLoader> dependencies = new ArrayList<>();
                for (String dependency : concat(description.depends(), description.softDepends())) {
                    Loaded loaded = plugins.get(dependency);
                    if (loaded != null) {
                        dependencies.add(loaded.loader());
                    }
                }
                PluginClassLoader loader = new PluginClassLoader(candidate.jar().toUri().toURL(),
                        PluginLoader.class.getClassLoader(), dependencies);
                Class<?> main = Class.forName(description.main(), true, loader);
                if (!BeaconPlugin.class.isAssignableFrom(main)) {
                    loader.close();
                    throw new IllegalStateException(description.main() + " does not extend BeaconPlugin");
                }
                BeaconPlugin instance = (BeaconPlugin) main.getDeclaredConstructor().newInstance();
                instance.init(proxy, description, directory.resolve(description.id()),
                        LoggerFactory.getLogger(description.name()));
                plugins.put(description.id(), new Loaded(description, instance, loader));
                instance.onLoad();
                LOGGER.info("Loaded {} {}", description.name(), description.version());
            } catch (Throwable t) {
                LOGGER.error("Cannot load plugin {} ({})", description.id(), candidate.jar().getFileName(), t);
                plugins.remove(description.id());
            }
        }
    }

    public synchronized void enableAll() {
        // Dependency order: a plugin whose dependency failed to enable is not enabled either, it would run
        // against a plugin that is not there (and fail in ways far harder to read).
        Set<String> failed = new HashSet<>();
        for (Loaded loaded : List.copyOf(plugins.values())) {
            String id = loaded.description().id();
            Optional<String> missing = loaded.description().depends().stream().filter(failed::contains).findFirst();
            if (missing.isPresent()) {
                LOGGER.error("Plugin {} needs {}, which failed to enable; not enabling it", id, missing.get());
                failed.add(id);
                unload(loaded);
                plugins.remove(id);
                continue;
            }
            try {
                loaded.instance().onEnable();
            } catch (Throwable t) {
                LOGGER.error("Plugin {} failed to enable; disabling it", id, t);
                failed.add(id);
                disable(loaded);
                plugins.remove(id);
            }
        }
    }

    /** Disables every plugin, dependents before their dependencies. */
    public synchronized void disableAll() {
        List<Loaded> reversed = new ArrayList<>(plugins.values());
        java.util.Collections.reverse(reversed);
        for (Loaded loaded : reversed) {
            disable(loaded);
        }
        plugins.clear();
    }

    private void disable(Loaded loaded) {
        try {
            loaded.instance().onDisable();
        } catch (Throwable t) {
            LOGGER.error("Plugin {} failed to disable cleanly", loaded.description().id(), t);
        }
        unload(loaded);
    }

    /** Takes back what the plugin registered and closes its class loader. */
    private void unload(Loaded loaded) {
        events.unregisterAll(loaded.instance());
        commands.unregisterAll(loaded.instance());
        scheduler.cancelAll(loaded.instance());
        try {
            loaded.loader().close();
        } catch (IOException e) {
            LOGGER.debug("Cannot close the class loader of {}", loaded.description().id(), e);
        }
    }

    /** Dependency order; plugins with a missing hard dependency or in a cycle are skipped. */
    private static List<Candidate> sort(Map<String, Candidate> candidates) {
        List<Candidate> ordered = new ArrayList<>();
        Set<String> done = new HashSet<>();
        Set<String> failed = new HashSet<>();
        for (String id : candidates.keySet()) {
            visit(id, candidates, done, failed, new HashSet<>(), ordered);
        }
        return ordered;
    }

    private static boolean visit(String id, Map<String, Candidate> candidates, Set<String> done, Set<String> failed,
                                 Set<String> visiting, List<Candidate> ordered) {
        if (done.contains(id)) {
            return true;
        }
        if (failed.contains(id)) {
            return false;
        }
        Candidate candidate = candidates.get(id);
        if (candidate == null || !visiting.add(id)) {
            if (candidate != null) {
                LOGGER.error("Plugin {} is part of a dependency cycle; skipping it", id);
            }
            failed.add(id);
            return false;
        }
        for (String dependency : candidate.description().depends()) {
            if (!candidates.containsKey(dependency)) {
                LOGGER.error("Plugin {} needs {}, which is not installed; skipping it", id, dependency);
                failed.add(id);
                return false;
            }
            if (!visit(dependency, candidates, done, failed, visiting, ordered)) {
                LOGGER.error("Plugin {} needs {}, which failed to load; skipping it", id, dependency);
                failed.add(id);
                return false;
            }
        }
        for (String dependency : candidate.description().softDepends()) {
            if (candidates.containsKey(dependency)) {
                visit(dependency, candidates, done, failed, visiting, ordered);
            }
        }
        visiting.remove(id);
        done.add(id);
        ordered.add(candidate);
        return true;
    }

    static PluginDescription readDescription(Path jar) throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            JarEntry entry = file.getJarEntry(DESCRIPTOR);
            if (entry == null) {
                throw new IOException("no " + DESCRIPTOR + " inside");
            }
            Map<String, Object> yaml;
            try (InputStream in = file.getInputStream(entry)) {
                Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
                if (!(loaded instanceof Map<?, ?> map)) {
                    throw new IOException(DESCRIPTOR + " is empty or not a mapping");
                }
                yaml = new LinkedHashMap<>();
                map.forEach((k, v) -> yaml.put(String.valueOf(k), v));
            }
            String id = string(yaml, "id", null);
            if (id == null || !ID.matcher(id).matches()) {
                throw new IOException("'id' must be lowercase letters, digits, '-' or '_' (got " + id + ")");
            }
            String main = string(yaml, "main", null);
            if (main == null) {
                throw new IOException("'main' is required");
            }
            return new PluginDescription(id, string(yaml, "name", id), string(yaml, "version", "unknown"), main,
                    string(yaml, "description", ""), list(yaml, "authors"), list(yaml, "depends"),
                    list(yaml, "soft-depends"));
        }
    }

    private static String string(Map<String, Object> yaml, String key, String def) {
        Object value = yaml.get(key);
        return value == null ? def : String.valueOf(value);
    }

    private static List<String> list(Map<String, Object> yaml, String key) {
        Object value = yaml.get(key);
        if (value instanceof List<?> list) {
            return list.stream().map(item -> String.valueOf(item).toLowerCase(Locale.ROOT)).toList();
        }
        return value == null ? List.of() : List.of(String.valueOf(value).toLowerCase(Locale.ROOT));
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /** Class loader of one plugin; falls back to the loaders of its dependencies. */
    static final class PluginClassLoader extends URLClassLoader {

        static {
            ClassLoader.registerAsParallelCapable();
        }

        private final List<PluginClassLoader> dependencies;

        PluginClassLoader(URL jar, ClassLoader parent, List<PluginClassLoader> dependencies) {
            super(new URL[]{jar}, parent);
            this.dependencies = List.copyOf(dependencies);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            try {
                return super.loadClass(name, resolve);
            } catch (ClassNotFoundException notHere) {
                for (PluginClassLoader dependency : dependencies) {
                    try {
                        return dependency.loadClass(name, resolve);
                    } catch (ClassNotFoundException ignored) {
                        // Try the next dependency.
                    }
                }
                throw notHere;
            }
        }
    }
}
