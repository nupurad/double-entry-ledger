package com.nupurad.ledger.ledger;

import java.util.UUID;

/**
 * A net change to one account's stored balance, on its normal side.
 *
 * @param shardCount how many rows hold this account's balance; 1 means the
 *                   account's own balance column
 */
public record BalanceChange(UUID accountId, long change, boolean allowNegative, int shardCount) {

    /** True if this change must not take the balance below zero. */
    public boolean guarded() {
        return change < 0 && !allowNegative;
    }

    public boolean sharded() {
        return shardCount > 1;
    }
}
