package org.pnx.beacon.proxy.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pnx.beacon.api.plugin.BeaconPlugin;
import org.pnx.beacon.proxy.command.CommandManagerImpl;
import org.pnx.beacon.proxy.event.EventManagerImpl;
import org.pnx.beacon.proxy.scheduler.SchedulerImpl;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginLoaderTest {

    public static final class Broken extends BeaconPlugin {
        @Override
        public void onEnable() {
            throw new IllegalStateException("cannot start");
        }
    }

    public static final class Dependent extends BeaconPlugin {
        static volatile boolean enabled;

        @Override
        public void onEnable() {
            enabled = true;
        }
    }

    public static final class Independent extends BeaconPlugin {
        static volatile boolean enabled;

        @Override
        public void onEnable() {
            enabled = true;
        }
    }

    private static void jar(Path directory, String id, Class<?> main, String depends) throws Exception {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(directory.resolve(id + ".jar")))) {
            out.putNextEntry(new JarEntry("beacon-plugin.yml"));
            out.write(("id: " + id + "\nmain: " + main.getName() + "\n" + (depends == null ? "" : "depends: [" + depends + "]\n"))
                    .getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    private static org.pnx.beacon.api.ProxyServer fakeProxy() {
        return (org.pnx.beacon.api.ProxyServer) java.lang.reflect.Proxy.newProxyInstance(
                PluginLoaderTest.class.getClassLoader(), new Class<?>[]{org.pnx.beacon.api.ProxyServer.class},
                (proxy, method, args) -> method.getName().equals("toString") ? "fake" : null);
    }

    @Test
    void aPluginWhoseDependencyFailedIsNotEnabled(@TempDir Path directory) throws Exception {
        jar(directory, "broken", Broken.class, null);
        jar(directory, "dependent", Dependent.class, "broken");
        jar(directory, "independent", Independent.class, null);
        Dependent.enabled = false;
        Independent.enabled = false;
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        PluginLoader loader = new PluginLoader(fakeProxy(), new EventManagerImpl(executor), new CommandManagerImpl(() -> "no"),
                new SchedulerImpl(executor));
        loader.loadAll(directory);
        assertEquals(3, loader.getPlugins().size());
        loader.enableAll();
        assertFalse(Dependent.enabled, "its dependency never started");
        assertTrue(Independent.enabled);
        assertEquals(1, loader.getPlugins().size());
        loader.disableAll();
        executor.shutdown();
    }
}
