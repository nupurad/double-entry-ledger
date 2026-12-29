package com.nupurad.ledger.invariant;

import java.util.UUID;

/**
 * An account whose stored balance disagrees with the sum of its entries.
 * The entries are the source of truth, so {@code derivedBalance} is the real one.
 */
public record AccountDrift(UUID accountId, String name, long storedBalance, long derivedBalance) {

    public long difference() {
        return storedBalance - derivedBalance;
    }
}
