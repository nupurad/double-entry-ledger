package com.nupurad.ledger.ledger;

import java.util.List;

/**
 * Applies a transaction's balance changes inside the caller's database
 * transaction. Implementations differ only in how they stay correct when
 * many transactions touch the same accounts at once.
 */
public interface BalanceUpdater {

    /**
     * @param changes one entry per account, already sorted in lock order
     * @throws InsufficientFundsException if a guarded change would go below zero
     * @throws OptimisticLockConflictException if another transaction changed an account first
     */
    void apply(List<BalanceChange> changes);

    /** True if {@link #apply} can throw {@link OptimisticLockConflictException}, so the caller should retry. */
    default boolean retriesOnConflict() {
        return false;
    }
}
