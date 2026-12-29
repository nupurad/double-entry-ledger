package com.nupurad.ledger.idempotency;

import java.util.UUID;

/**
 * The exact response first sent for an idempotency key, kept so a retry gets
 * the same answer: a success (with the posted transaction's id) or a 4xx
 * business error as an RFC 9457 problem body.
 */
public record StoredResponse(int status, String body, UUID transactionId) {

    public boolean isSuccess() {
        return status >= 200 && status < 300;
    }
}
