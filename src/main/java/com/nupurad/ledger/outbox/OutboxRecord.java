package com.nupurad.ledger.outbox;

import java.util.UUID;

/** A queued event as the relay reads it: the payload is already serialized JSON. */
public record OutboxRecord(long id, UUID eventId, String eventType, UUID aggregateId, String payload) {
}
