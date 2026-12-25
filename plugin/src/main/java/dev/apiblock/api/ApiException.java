package dev.apiblock.api;

/**
 * Aborts request handling with a specific HTTP status and a message that is safe to show to the caller.
 */
public final class ApiException extends RuntimeException {

    private final int status;

    public ApiException(int status, String message) {
        super(message, null, false, false);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }
}
