package com.nupurad.ledger.idempotency;

/** What is stored per key: a hash of the request and the response it produced. */
public record IdempotencyRecord(String requestHash, StoredResponse response) {
}
