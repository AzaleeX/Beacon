package org.pnx.beacon.proxy.auth;

/**
 * A login could not be verified.
 */
public final class AuthException extends Exception {

    public enum Kind {
        /** The client sent something malformed or wrongly signed. */
        INVALID,
        /** The player is not signed in to Xbox Live while the proxy requires it. */
        NOT_AUTHENTICATED,
        /** Xbox Live could not be reached to verify the login. */
        SERVICE_UNAVAILABLE
    }

    private final Kind kind;

    public AuthException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public AuthException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
