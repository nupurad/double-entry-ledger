package com.nupurad.ledger.common;

/**
 * A transaction kept losing races for the same accounts and gave up. Mapped to
 * 503 with Retry-After. Deliberately NOT an {@link ApiException}: it is a
 * temporary server-side condition, so it is never stored for idempotent
 * replay, and a retry with the same key runs again.
 */
public class ConcurrencyConflictException extends RuntimeException {

    public ConcurrencyConflictException(int attempts) {
        super("Gave up after " + attempts + " attempts because the accounts kept changing; retry shortly");
    }
}
