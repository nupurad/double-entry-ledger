package com.nupurad.ledger.ledger;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * PESSIMISTIC: lock every account first, then check funds in Java, then write.
 *
 * <p>It uses {@code FOR NO KEY UPDATE}, not {@code FOR UPDATE}: inserting an
 * entry takes a {@code KEY SHARE} lock on its account (the foreign key), and
 * {@code FOR UPDATE} conflicts with that, so two transfers on the same accounts
 * would deadlock. {@code FOR NO KEY UPDATE} is the lock a plain UPDATE of a
 * non-key column takes, and it does not conflict with {@code KEY SHARE}.
 */
public class PessimisticBalanceUpdater implements BalanceUpdater {

    private record LockedRow(UUID id, long balance) {
    }

    private static final RowMapper<LockedRow> LOCKED_ROW =
            (rs, rowNum) -> new LockedRow(rs.getObject("id", UUID.class), rs.getLong("balance"));

    private final JdbcClient jdbc;

    public PessimisticBalanceUpdater(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void apply(List<BalanceChange> changes) {
        List<UUID> ids = changes.stream().map(BalanceChange::accountId).toList();
        // ORDER BY id: rows are locked in the same order by every transaction, so no deadlocks.
        Map<UUID, Long> lockedBalances = new HashMap<>();
        jdbc.sql("""
                        SELECT id, balance FROM accounts
                        WHERE id IN (:ids)
                        ORDER BY id
                        FOR NO KEY UPDATE
                        """)
                .param("ids", ids)
                .query(LOCKED_ROW)
                .list()
                .forEach(row -> lockedBalances.put(row.id(), row.balance()));

        // The rows are locked: nobody else can change these balances until we commit.
        for (BalanceChange change : changes) {
            long newBalance = Math.addExact(lockedBalances.get(change.accountId()), change.change());
            if (change.guarded() && newBalance < 0) {
                throw new InsufficientFundsException(change.accountId());
            }
        }
        for (BalanceChange change : changes) {
            jdbc.sql("UPDATE accounts SET balance = :balance, version = version + 1 WHERE id = :id")
                    .param("balance", Math.addExact(lockedBalances.get(change.accountId()), change.change()))
                    .param("id", change.accountId())
                    .update();
        }
    }
}
