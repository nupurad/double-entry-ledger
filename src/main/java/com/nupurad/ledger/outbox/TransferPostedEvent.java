package com.nupurad.ledger.outbox;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.nupurad.ledger.ledger.Direction;

/**
 * What the ledger tells the world when money has moved. One event per account
 * involved, so a consumer interested in one account reads a stream about that
 * account and nothing else.
 *
 * <p>This is a published contract, deliberately separate from the ledger's own
 * records: the database schema can change without breaking consumers, and a
 * field only disappears from here on purpose.
 *
 * @param accountId      the account this event is addressed to
 * @param direction      how the transaction moved that account, netted across its postings
 * @param amountMinor    the net amount for that account, in minor units
 * @param counterpartyId the other account, when the transaction had exactly two
 */
public record TransferPostedEvent(
        UUID eventId,
        Instant occurredAt,
        UUID accountId,
        Direction direction,
        long amountMinor,
        String currency,
        UUID counterpartyId,
        Transaction transaction) {

    public static final String TYPE = "TransferPosted";

    /** The whole transaction, so a consumer never has to call back into the ledger. */
    public record Transaction(
            UUID id,
            String type,
            String status,
            String currency,
            long amountMinor,
            String description,
            Instant postedAt,
            List<Posting> postings) {
    }

    public record Posting(UUID accountId, Direction direction, long amountMinor) {
    }
}
