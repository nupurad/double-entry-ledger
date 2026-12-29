package com.nupurad.ledger.account;

import java.time.Instant;
import java.util.UUID;

/**
 * An account and its current balance in minor units (cents), stored on the
 * account's normal side. The entries remain the source of truth.
 */
public record Account(
        UUID id,
        String name,
        AccountType type,
        String currency,
        long balance,
        boolean allowNegative,
        Instant createdAt) {
}
