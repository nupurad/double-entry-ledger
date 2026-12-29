package com.nupurad.ledger.ledger;

import java.util.ArrayList;
import java.util.List;

/**
 * Sends each account's balance change down the right path: sharded accounts to
 * {@link ShardBalanceWriter}, every other account to the configured strategy
 * (ATOMIC, PESSIMISTIC or OPTIMISTIC).
 *
 * <p>Deadlock safety still holds. The split is decided by the accounts
 * themselves, not by the caller, so every transaction writes unsharded
 * accounts first and sharded ones second, and keeps account-id order inside
 * each group. Two transactions therefore take their locks in the same order.
 */
public class ShardAwareBalanceUpdater implements BalanceUpdater {

    private final BalanceUpdater delegate;
    private final ShardBalanceWriter shards;

    public ShardAwareBalanceUpdater(BalanceUpdater delegate, ShardBalanceWriter shards) {
        this.delegate = delegate;
        this.shards = shards;
    }

    @Override
    public void apply(List<BalanceChange> changes) {
        List<BalanceChange> unsharded = new ArrayList<>(changes.size());
        List<BalanceChange> sharded = new ArrayList<>();
        for (BalanceChange change : changes) {
            (change.sharded() ? sharded : unsharded).add(change);
        }
        if (!unsharded.isEmpty()) {
            delegate.apply(unsharded);
        }
        for (BalanceChange change : sharded) {
            shards.apply(change);
        }
    }

    @Override
    public boolean retriesOnConflict() {
        return delegate.retriesOnConflict();
    }

    /** The configured strategy underneath, for tests and logging. */
    public BalanceUpdater delegate() {
        return delegate;
    }
}
