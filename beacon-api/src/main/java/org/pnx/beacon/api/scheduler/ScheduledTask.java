package org.pnx.beacon.api.scheduler;

import org.pnx.beacon.api.plugin.BeaconPlugin;

public interface ScheduledTask {

    BeaconPlugin owner();

    void cancel();

    boolean isCancelled();
}
