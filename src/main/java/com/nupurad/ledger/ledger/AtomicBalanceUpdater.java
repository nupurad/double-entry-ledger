package com.nupurad.ledger.ledger;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * ATOMIC: one conditional UPDATE per account. Postgres locks the row,
 * re-checks the WHERE clause against the latest committed balance, and
 * writes, all in one statement, so there is no separate read to go stale.
 */
public class AtomicBalanceUpdater implements BalanceUpdater {

    private final JdbcClient jdbc;

    public AtomicBalanceUpdater(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void apply(List<BalanceChange> changes) {
        for (BalanceChange change : changes) {
            String sql = change.guarded()
                    ? "UPDATE accounts SET balance = balance + :change, version = version + 1"
                            + " WHERE id = :id AND balance + :change >= 0"
                    : "UPDATE accounts SET balance = balance + :change, version = version + 1 WHERE id = :id";
            int updated = jdbc.sql(sql)
                    .param("change", change.change())
                    .param("id", change.accountId())
                    .update();
            if (updated != 1) {
                throw new InsufficientFundsException(change.accountId());
            }
        }
    }
}
