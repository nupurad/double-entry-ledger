package com.nupurad.ledger.ledger;

import java.util.UUID;

/** A net change to one account's stored balance, on its normal side. */
public record BalanceChange(UUID accountId, long change, boolean allowNegative) {

    /** True if this change must not take the balance below zero. */
    public boolean guarded() {
        return change < 0 && !allowNegative;
    }
}
