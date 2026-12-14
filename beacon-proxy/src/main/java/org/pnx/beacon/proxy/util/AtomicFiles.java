package org.pnx.beacon.proxy.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Saves a data file so a crash or a power cut leaves either the old file or the new one, never a half
 * written or empty one: the text goes to a temporary file next to it, is forced to disk, then replaces
 * the file in one rename. Every store of Beacon (bans, accounts, mutes, maintenance, shared data, paired
 * servers) saves through here.
 */
public final class AtomicFiles {

    /** On Windows an antivirus or the search indexer may hold the file a moment: the rename is retried. */
    private static final int RENAME_ATTEMPTS = 5;
    private static final long RENAME_BACKOFF_MILLIS = 20;

    private AtomicFiles() {
    }

    public static void writeString(Path file, String text) throws IOException {
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        // A name of its own: two saves of one file at once must not write into the same temporary file.
        Path temporary = target.resolveSibling(target.getFileName() + "."
                + Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong()) + ".tmp");
        ByteBuffer bytes = StandardCharsets.UTF_8.encode(text);
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            // Without this the rename can reach the disk before the data: an empty file after a power cut.
            channel.force(true);
        } catch (IOException | RuntimeException e) {
            // A full disk: the half-written copy goes, the old file stays as it was.
            Files.deleteIfExists(temporary);
            throw e;
        }
        replace(temporary, target);
    }

    private static void replace(Path temporary, Path target) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                try {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AccessDeniedException e) {
                retryOrThrow(attempt, temporary, e);
            } catch (FileSystemException e) {
                if (e.getMessage() == null || !e.getMessage().contains("used by another process")) {
                    Files.deleteIfExists(temporary);
                    throw e;
                }
                retryOrThrow(attempt, temporary, e);
            }
        }
    }

    private static void retryOrThrow(int attempt, Path temporary, IOException failure) throws IOException {
        if (attempt >= RENAME_ATTEMPTS) {
            Files.deleteIfExists(temporary);
            throw failure;
        }
        try {
            Thread.sleep(RENAME_BACKOFF_MILLIS * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Files.deleteIfExists(temporary);
            throw failure;
        }
    }
}
