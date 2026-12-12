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

    /**
     * Created on first use, so --version and --help neither start Log4j nor create logs/ in the folder
     * they are run from.
     */
    private static final class Log {
        static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    }

    private BeaconLauncher() {
    }

    private static final String USAGE = """
            Usage: java -jar Beacon.jar [option]

            Without an option Beacon starts, in the current folder (config.yml, logs, plugins...).
            On the first start an interactive wizard writes config.yml.

            Options:
              --setup, --wizard     run the setup wizard again, then start
              --version, -v         print the version and what this build supports
              --version --json      the same, as JSON
              --help, -h            print this help

            Once started, type "help" in the console for the commands.
            Documentation: https://github.com/PowerNukkitX/Beacon""";

    public static void main(String[] args) {
        String option = args.length > 0 ? args[0].toLowerCase(java.util.Locale.ROOT) : "";
        switch (option) {
            case "--version", "-v" -> {
                // Loading the codecs starts logging: give it a config without appenders, so no logs/ folder.
                System.setProperty("log4j2.configurationFile", "log4j2-cli.xml");
                VersionInfo info = VersionInfo.current();
                boolean json = args.length > 1 && args[1].equalsIgnoreCase("--json");
                System.out.println(json ? info.json() : info.text());
                return;
            }
            case "--help", "-h", "-?", "/?" -> {
                System.out.println(USAGE);
                return;
            }
            case "", "--setup", "--wizard" -> {
                // Start, below.
            }
            default -> {
                System.err.println("Unknown option: " + args[0]);
                System.err.println();
                System.err.println(USAGE);
                System.exit(2);
                return;
            }
        }
        // Leak detection costs CPU on every buffer; enable it always with -Dio.netty.leakDetection.level.
        if (System.getProperty("io.netty.leakDetection.level") == null) {
            System.setProperty("io.netty.leakDetection.level", "disabled");
        }
        Path dataDirectory = Path.of("");
        // Checked before Log4j starts: its startup would try to roll logs/latest.log, which the running
        // Beacon holds open, and print an error before ours. The proxy takes the lock for real later.
        if (isDirectoryInUse(dataDirectory)) {
            System.err.println(new DataDirectoryLock.HeldException(dataDirectory).getMessage());
            System.exit(1);
            return;
        }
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
            Log.LOGGER.info("Starting Beacon again");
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
                Log.LOGGER.warn("Beacon runs from the build folder ({}). A rebuild replaces this jar while it runs and "
                        + "\"gradlew clean\" deletes your config: copy Beacon.jar to its own folder and run it there.", folder);
            }
        } catch (Exception ignored) {
            // Not from a jar file: nothing to warn about.
        }
    }

    private static boolean isDirectoryInUse(Path dataDirectory) {
        try {
            java.util.Optional<DataDirectoryLock> probe = DataDirectoryLock.acquire(dataDirectory);
            probe.ifPresent(DataDirectoryLock::close);
            return probe.isEmpty();
        } catch (java.io.IOException e) {
            // Unreadable folder: the proxy's own attempt reports it with the details.
            return false;
        }
    }

    /** Starts a proxy, or returns null after logging why it cannot run. */
    private static BeaconProxy start(Path dataDirectory) {
        BeaconProxy proxy = new BeaconProxy(dataDirectory);
        try {
            proxy.start();
            return proxy;
        } catch (ConfigException e) {
            Log.LOGGER.error(e.getMessage());
            Log.LOGGER.error("Fix config.yml and start Beacon again.");
        } catch (DataDirectoryLock.HeldException e) {
            Log.LOGGER.error(e.getMessage());
        } catch (Throwable t) {
            if (isPortInUse(t) && proxy.config() != null) {
                Log.LOGGER.error("Port {} (UDP) is already used by another program, maybe another Beacon or a server. "
                        + "Stop it or change listener.port in config.yml.", proxy.config().listener().port());
            } else {
                Log.LOGGER.error("Beacon failed to start", t);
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
