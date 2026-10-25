package org.pnx.beacon.api.event.proxy;

/**
 * Fired when the proxy stops, after players were disconnected and before plugins are disabled.
 */
public record ProxyShutdownEvent() {
}
