package org.pnx.beacon.proxy.scheduler;

import org.pnx.beacon.api.plugin.BeaconPlugin;
import org.pnx.beacon.api.scheduler.ScheduledTask;
import org.pnx.beacon.api.scheduler.Scheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One timer thread decides when tasks run; tasks themselves run on virtual threads, so a blocking or
 * slow task never delays the others. A repeating task never overlaps itself: a run due while the previous
 * one is still going is skipped.
 */
public final class SchedulerImpl implements Scheduler {

    private static final Logger LOGGER = LoggerFactory.getLogger(SchedulerImpl.class);

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("beacon-scheduler").daemon(true).factory());
    private final ExecutorService workers;
    private final Set<TaskImpl> tasks = ConcurrentHashMap.newKeySet();
    /** Task bodies running right now; the shutdown waits for them. */
    private final java.util.concurrent.atomic.AtomicInteger active = new java.util.concurrent.atomic.AtomicInteger();

    public SchedulerImpl(ExecutorService workers) {
        this.workers = Objects.requireNonNull(workers);
    }

    @Override
    public ScheduledTask runAsync(BeaconPlugin plugin, Runnable task) {
        TaskImpl handle = new TaskImpl(plugin, task, false);
        handle.future = workers.submit(handle::runOnce);
        return handle;
    }

    @Override
    public ScheduledTask runLater(BeaconPlugin plugin, Runnable task, Duration delay) {
        TaskImpl handle = new TaskImpl(plugin, task, false);
        handle.future = timer.schedule(() -> {
            try {
                workers.execute(handle::runOnce);
            } catch (java.util.concurrent.RejectedExecutionException e) {
                tasks.remove(handle); // Stopping: the task will not run, and must not stay listed.
            }
        }, delay.toMillis(), TimeUnit.MILLISECONDS);
        return handle;
    }

    @Override
    public ScheduledTask repeat(BeaconPlugin plugin, Runnable task, Duration initialDelay, Duration period) {
        if (period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("period must be positive");
        }
        TaskImpl handle = new TaskImpl(plugin, task, true);
        handle.future = timer.scheduleAtFixedRate(handle::trigger, initialDelay.toMillis(), period.toMillis(),
                TimeUnit.MILLISECONDS);
        return handle;
    }

    @Override
    public void cancelAll(BeaconPlugin plugin) {
        for (TaskImpl task : tasks) {
            if (task.owner == plugin) {
                task.cancel();
            }
        }
    }

    public void shutdown() {
        shutdown(Duration.ofSeconds(5));
    }

    /**
     * Cancels every task, then waits up to {@code wait} for the runs already going: a save still running
     * would otherwise race the final save made after the scheduler stopped, or touch a store already closed.
     * Returns whether every run finished in time.
     */
    public boolean shutdown(Duration wait) {
        tasks.forEach(TaskImpl::cancel);
        timer.shutdownNow();
        long deadline = System.nanoTime() + wait.toNanos();
        while (active.get() > 0) {
            if (System.nanoTime() >= deadline) {
                LOGGER.warn("{} scheduled task(s) still running after {} ms; going on without them", active.get(),
                        wait.toMillis());
                return false;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private final class TaskImpl implements ScheduledTask {

        private final BeaconPlugin owner;
        private final Runnable task;
        private final boolean repeating;
        private final AtomicBoolean running = new AtomicBoolean();
        private volatile boolean cancelled;
        private volatile Future<?> future;

        TaskImpl(BeaconPlugin owner, Runnable task, boolean repeating) {
            this.owner = owner;
            this.task = Objects.requireNonNull(task, "task");
            this.repeating = repeating;
            tasks.add(this);
        }

        void trigger() {
            if (!cancelled && running.compareAndSet(false, true)) {
                try {
                    workers.execute(() -> {
                        try {
                            execute();
                        } finally {
                            running.set(false);
                        }
                    });
                } catch (java.util.concurrent.RejectedExecutionException e) {
                    // Thrown here it would end the repetition for good, with the task marked running.
                    running.set(false);
                }
            }
        }

        void runOnce() {
            try {
                execute();
            } finally {
                tasks.remove(this);
            }
        }

        private void execute() {
            if (cancelled) {
                return;
            }
            active.incrementAndGet();
            try {
                if (cancelled) {
                    return; // Cancelled between the check and the count: the shutdown may not wait for it.
                }
                task.run();
            } catch (Throwable t) {
                String name = owner == null ? "Beacon" : owner.getDescription().id();
                LOGGER.error("A {}task of {} failed", repeating ? "repeating " : "", name, t);
            } finally {
                active.decrementAndGet();
            }
        }

        @Override
        public BeaconPlugin owner() {
            return owner;
        }

        @Override
        public void cancel() {
            cancelled = true;
            tasks.remove(this);
            Future<?> current = future;
            if (current != null) {
                current.cancel(false);
            }
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }
}
