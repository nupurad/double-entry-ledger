package com.nupurad.ledger.account;

import java.time.Instant;
import java.util.UUID;

/**
 * An account and its current balance in minor units (cents), on the account's
 * normal side. For a sharded account ({@code shardCount > 1}) the balance is
 * the sum of its shards. The entries remain the source of truth.
 */
public record Account(
        UUID id,
        String name,
        AccountType type,
        String currency,
        long balance,
        boolean allowNegative,
        int shardCount,
        Instant createdAt) {

    public boolean sharded() {
        return shardCount > 1;
    }
}
