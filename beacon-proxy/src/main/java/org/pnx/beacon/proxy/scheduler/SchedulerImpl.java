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
        handle.future = timer.schedule(() -> workers.execute(handle::runOnce), delay.toMillis(), TimeUnit.MILLISECONDS);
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
        tasks.forEach(TaskImpl::cancel);
        timer.shutdownNow();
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
                workers.execute(() -> {
                    try {
                        execute();
                    } finally {
                        running.set(false);
                    }
                });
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
            try {
                task.run();
            } catch (Throwable t) {
                String name = owner == null ? "Beacon" : owner.getDescription().id();
                LOGGER.error("A {}task of {} failed", repeating ? "repeating " : "", name, t);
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
