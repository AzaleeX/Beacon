package org.pnx.beacon.api.scheduler;

import org.pnx.beacon.api.plugin.BeaconPlugin;

import java.time.Duration;

/**
 * Runs plugin tasks off the network threads. Tasks may block (they run on virtual threads); an exception
 * thrown by a task is logged and, for repeating tasks, does not stop later runs.
 */
public interface Scheduler {

    ScheduledTask runAsync(BeaconPlugin plugin, Runnable task);

    ScheduledTask runLater(BeaconPlugin plugin, Runnable task, Duration delay);

    ScheduledTask repeat(BeaconPlugin plugin, Runnable task, Duration initialDelay, Duration period);

    void cancelAll(BeaconPlugin plugin);
}
