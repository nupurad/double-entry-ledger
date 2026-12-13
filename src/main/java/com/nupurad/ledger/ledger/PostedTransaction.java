package com.nupurad.ledger.ledger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record PostedTransaction(
        UUID id,
        TransactionType type,
        TransactionStatus status,
        String currency,
        long amountMinor,
        String description,
        Instant createdAt,
        List<Entry> entries) {
}
