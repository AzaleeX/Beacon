package org.pnx.beacon.forwarding;

/**
 * Thrown when forwarded data is missing, malformed, expired or not signed with the shared secret.
 */
public final class ForwardingException extends Exception {

    public ForwardingException(String message) {
        super(message);
    }
}
