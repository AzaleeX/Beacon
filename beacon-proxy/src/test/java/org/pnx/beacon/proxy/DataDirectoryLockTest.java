package org.pnx.beacon.proxy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataDirectoryLockTest {

    @Test
    void oneProxyPerFolderAndFreedOnStop(@TempDir Path dir) throws Exception {
        Optional<DataDirectoryLock> first = DataDirectoryLock.acquire(dir);
        assertTrue(first.isPresent());
        assertFalse(DataDirectoryLock.acquire(dir).isPresent(), "a second proxy on the same folder is refused");
        DataDirectoryLock other = DataDirectoryLock.acquire(dir.resolve("other")).orElseThrow();
        other.close();
        first.get().close();
        Optional<DataDirectoryLock> again = DataDirectoryLock.acquire(dir);
        assertTrue(again.isPresent(), "a restarted proxy takes the folder back");
        again.get().close();
    }
}
