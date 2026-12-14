package org.pnx.beacon.proxy.util;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs a store's save on a thread of its own, never on the caller's: a save syncs the disk, which must not
 * stall a network thread. Requests made while a save is queued are merged into it; one made while a save
 * runs queues one more, so the last state always reaches the disk.
 */
public final class BackgroundSaver {

    private final Runnable save;
    private final ExecutorService executor;
    private final AtomicBoolean queued = new AtomicBoolean();

    public BackgroundSaver(String name, Runnable save) {
        this.save = save;
        this.executor = Executors.newSingleThreadExecutor(Thread.ofVirtual().name(name).factory());
    }

    /** Asks for a save soon. */
    public void request() {
        if (!queued.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                queued.set(false); // From here, a new request queues another save: it may see newer state.
                save.run();
            });
        } catch (RejectedExecutionException e) {
            // Closed: the proxy is stopping, save right here.
            queued.set(false);
            save.run();
        }
    }

    /** Finishes the saves asked for, waiting up to 10 seconds; later requests save on the caller's thread. */
    public void close() {
        executor.shutdown();
        try {
            executor.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
