package org.pnx.beacon.proxy.scaling;

import org.pnx.beacon.proxy.config.BeaconConfig;

import java.io.IOException;

/** Starts and stops the server instances auto scaling decides on. */
public interface ServerLauncher {

    /** A running instance. */
    interface Instance {
        /** Asks the server to stop cleanly; it is killed if it has not stopped after {@code graceMillis}. */
        void stop(long graceMillis);

        boolean isAlive();
    }

    /**
     * Starts the server {@code name} of {@code group}, listening on {@code port}.
     *
     * @throws IOException when it cannot be prepared or started
     */
    Instance start(BeaconConfig.ScalingGroup group, String name, int port) throws IOException;
}
