package com.nupurad.ledger.idempotency;

/** A response, and whether it was replayed from an earlier request with the same key. */
public record IdempotentResult(StoredResponse response, boolean replayed) {
}
