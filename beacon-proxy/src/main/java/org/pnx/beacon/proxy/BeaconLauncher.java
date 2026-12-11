package org.pnx.beacon.proxy;

import org.apache.logging.log4j.LogManager;
import org.pnx.beacon.proxy.config.ConfigException;
import org.pnx.beacon.proxy.config.SetupWizard;
import org.pnx.beacon.proxy.console.BeaconConsole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.BindException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

public final class BeaconLauncher {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");

    private BeaconLauncher() {
    }

    public static void main(String[] args) {
        if (args.length > 0 && (args[0].equalsIgnoreCase("--version") || args[0].equalsIgnoreCase("-v"))) {
            VersionInfo info = VersionInfo.current();
            boolean json = args.length > 1 && args[1].equalsIgnoreCase("--json");
            System.out.println(json ? info.json() : info.text());
            return;
        }
        // Leak detection costs CPU on every buffer; enable it always with -Dio.netty.leakDetection.level.
        if (System.getProperty("io.netty.leakDetection.level") == null) {
            System.setProperty("io.netty.leakDetection.level", "disabled");
        }
        Path dataDirectory = Path.of("");
        warnIfRunFromBuildOutput();
        boolean forced = args.length > 0 && (args[0].equalsIgnoreCase("--wizard")
                || args[0].equalsIgnoreCase("--setup"));
        // Interactive setup wizard: runs on first start, or on demand with --wizard / --setup.
        SetupWizard.runIfNeeded(dataDirectory, dataDirectory.resolve("config.yml"), forced);
        BeaconProxy proxy = start(dataDirectory);
        if (proxy == null) {
            exit(1);
            return;
        }
        // The console and the shutdown hook outlive a restart, so they always act on the running proxy.
        AtomicReference<BeaconProxy> current = new AtomicReference<>(proxy);
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().name("beacon-shutdown").unstarted(() -> {
            current.get().shutdown("JVM is stopping");
            LogManager.shutdown();
        }));
        // The console ends when input ends too; the proxy keeps running until "end" or a signal.
        Thread.ofPlatform().name("beacon-console").daemon(true).start(() -> new BeaconConsole(current::get).start());

        while (true) {
            proxy.awaitShutdown();
            if (!proxy.isRestartRequested()) {
                break;
            }
            LOGGER.info("Starting Beacon again");
            proxy = start(dataDirectory);
            if (proxy == null) {
                exit(1);
                return;
            }
            current.set(proxy);
        }
        exit(0);
    }

    /**
     * Running straight from build/libs works until the next build replaces Beacon.jar under the running
     * process (classes then fail to load) or "gradlew clean" deletes config.yml and the data next to it.
     */
    private static void warnIfRunFromBuildOutput() {
        try {
            Path jar = Path.of(BeaconLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path folder = jar.getParent();
            if (jar.toString().endsWith(".jar") && folder != null && folder.getFileName() != null
                    && folder.getFileName().toString().equals("libs") && folder.getParent() != null
                    && folder.getParent().getFileName() != null
                    && folder.getParent().getFileName().toString().equals("build")) {
                LOGGER.warn("Beacon runs from the build folder ({}). A rebuild replaces this jar while it runs and "
                        + "\"gradlew clean\" deletes your config: copy Beacon.jar to its own folder and run it there.", folder);
            }
        } catch (Exception ignored) {
            // Not from a jar file: nothing to warn about.
        }
    }

    /** Starts a proxy, or returns null after logging why it cannot run. */
    private static BeaconProxy start(Path dataDirectory) {
        BeaconProxy proxy = new BeaconProxy(dataDirectory);
        try {
            proxy.start();
            return proxy;
        } catch (ConfigException e) {
            LOGGER.error(e.getMessage());
            LOGGER.error("Fix config.yml and start Beacon again.");
        } catch (Throwable t) {
            if (isPortInUse(t) && proxy.config() != null) {
                LOGGER.error("Port {} (UDP) is already used by another program, maybe another Beacon or a server. "
                        + "Stop it or change listener.port in config.yml.", proxy.config().listener().port());
            } else {
                LOGGER.error("Beacon failed to start", t);
            }
        }
        proxy.shutdown("Startup failed");
        return null;
    }

    private static boolean isPortInUse(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof BindException) {
                return true;
            }
        }
        return false;
    }

    private static void exit(int status) {
        LogManager.shutdown();
        System.exit(status);
    }
}
