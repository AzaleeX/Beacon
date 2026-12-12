package org.pnx.beacon.proxy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;

/**
 * Keeps a second Beacon off a data directory already in use. Two proxies on the same folder each keep
 * their own copy of the bans, accounts and mutes and overwrite the other's files at every save, so
 * changes are silently lost. The lock is held by the operating system: it goes away with the process,
 * even after a crash, so a stale lock file never blocks a start.
 */
final class DataDirectoryLock implements AutoCloseable {

    static final String FILE_NAME = ".beacon.lock";

    /** Another Beacon already runs on this data directory. */
    static final class HeldException extends IOException {
        HeldException(Path directory) {
            super("Another Beacon is already running from " + directory.toAbsolutePath().normalize()
                    + ". Stop it first, or give this one its own folder.");
        }
    }

    private final FileChannel channel;
    private final FileLock lock;

    private DataDirectoryLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    /** Takes the lock of {@code directory}; empty when another Beacon holds it. */
    static Optional<DataDirectoryLock> acquire(Path directory) throws IOException {
        Files.createDirectories(directory);
        FileChannel channel = FileChannel.open(directory.resolve(FILE_NAME),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                channel.close();
                return Optional.empty();
            }
            return Optional.of(new DataDirectoryLock(channel, lock));
        } catch (OverlappingFileLockException e) {
            // Held by this very process (a proxy that has not finished stopping).
            channel.close();
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    @Override
    public void close() {
        try {
            lock.release();
        } catch (IOException ignored) {
            // The channel closing below releases it anyway.
        }
        try {
            channel.close();
        } catch (IOException ignored) {
            // Nothing left to do: the process exit frees it.
        }
    }
}
