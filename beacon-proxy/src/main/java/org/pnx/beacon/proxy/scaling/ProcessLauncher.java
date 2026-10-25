package org.pnx.beacon.proxy.scaling;

import org.pnx.beacon.proxy.config.BeaconConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Starts each instance as a process from a copy of the group's template folder.
 * <p>
 * The copy is personalised: {@code {{PORT}}} and {@code {{NAME}}} are replaced in its text config files
 * ({@code .yml}, {@code .yaml}, {@code .properties}, {@code .json}, {@code .toml}), and the {@code port}
 * of {@code pnx.yml} is set, since PowerNukkitX takes its port from there over the command line. The
 * server console is written to {@code console.log} in the instance folder; stopping sends {@code stop}
 * on its standard input.
 */
public final class ProcessLauncher implements ServerLauncher {

    private static final Logger LOGGER = LoggerFactory.getLogger("Beacon");
    private static final Pattern PNX_PORT = Pattern.compile("(?m)^(\\s*port:\\s*)\\d+");
    private static final List<String> TEXT_FILES = List.of(".yml", ".yaml", ".properties", ".json", ".toml");

    private final Path baseDirectory;

    public ProcessLauncher(Path baseDirectory) {
        this.baseDirectory = baseDirectory;
    }

    @Override
    public Instance start(BeaconConfig.ScalingGroup group, String name, int port) throws IOException {
        Path template = baseDirectory.resolve(group.template());
        if (!Files.isDirectory(template)) {
            throw new IOException("template folder " + template + " does not exist");
        }
        Path folder = baseDirectory.resolve(group.directory()).resolve(name);
        if (Files.exists(folder)) {
            deleteTree(folder);
        }
        copyTemplate(template, folder, name, port);

        List<String> command = group.command().stream()
                .map(part -> part.replace("{port}", Integer.toString(port)).replace("{name}", name))
                .toList();
        Process process = new ProcessBuilder(command)
                .directory(folder.toFile())
                .redirectErrorStream(true)
                .redirectOutput(folder.resolve("console.log").toFile())
                .start();
        LOGGER.info("Started {} on port {} (pid {})", name, port, process.pid());
        return new Instance() {
            @Override
            public void stop(long graceMillis) {
                try {
                    OutputStream input = process.getOutputStream();
                    input.write("stop\n".getBytes(StandardCharsets.UTF_8));
                    input.flush();
                } catch (IOException e) {
                    LOGGER.debug("Cannot ask {} to stop", name, e);
                }
                Thread.ofVirtual().start(() -> {
                    try {
                        if (!process.waitFor(graceMillis, TimeUnit.MILLISECONDS)) {
                            LOGGER.warn("{} did not stop in time; killing it", name);
                            process.destroyForcibly();
                        }
                        if (group.deleteOnStop()) {
                            process.waitFor(5, TimeUnit.SECONDS);
                            deleteTree(folder);
                        }
                    } catch (InterruptedException e) {
                        process.destroyForcibly();
                    } catch (IOException e) {
                        LOGGER.warn("Cannot delete the folder of {}: {}", name, e.getMessage());
                    }
                });
            }

            @Override
            public boolean isAlive() {
                return process.isAlive();
            }
        };
    }

    /** Copies {@code template} to {@code target}, filling the placeholders of its config files. */
    static void copyTemplate(Path template, Path target, String name, int port) throws IOException {
        Files.walkFileTree(template, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(template.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path copy = target.resolve(template.relativize(file).toString());
                String fileName = file.getFileName().toString().toLowerCase(Locale.ROOT);
                if (TEXT_FILES.stream().anyMatch(fileName::endsWith) && attrs.size() < 4 * 1024 * 1024) {
                    String text = Files.readString(file, StandardCharsets.UTF_8)
                            .replace("{{PORT}}", Integer.toString(port))
                            .replace("{{NAME}}", name);
                    if (fileName.equals("pnx.yml")) {
                        text = PNX_PORT.matcher(text).replaceFirst("$1" + port);
                    }
                    Files.writeString(copy, text, StandardCharsets.UTF_8);
                } else {
                    Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
