package com.nupurad.ledger.statement;

import java.time.Instant;
import java.util.UUID;

import com.nupurad.ledger.ledger.Direction;

/** One line of an account's statement, as the read model stores and serves it. */
public record StatementLine(
        UUID transactionId,
        Direction direction,
        long amountMinor,
        String currency,
        UUID counterpartyId,
        String description,
        Instant postedAt) {
}
