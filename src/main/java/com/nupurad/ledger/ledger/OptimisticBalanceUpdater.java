package com.nupurad.ledger.ledger;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OPTIMISTIC: read balances and versions without locking, check funds in
 * Java, then write each account only if its version is still the one read.
 * If another transaction got there first, the write matches zero rows and
 * {@link OptimisticLockConflictException} tells the poster to retry.
 */
public class OptimisticBalanceUpdater implements BalanceUpdater {

    private record Snapshot(long balance, long version) {
    }

    private record SnapshotRow(UUID id, long balance, long version) {
    }

    private static final RowMapper<SnapshotRow> SNAPSHOT_ROW = (rs, rowNum) -> new SnapshotRow(
            rs.getObject("id", UUID.class), rs.getLong("balance"), rs.getLong("version"));

    private final JdbcClient jdbc;

    public OptimisticBalanceUpdater(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void apply(List<BalanceChange> changes) {
        List<UUID> ids = changes.stream().map(BalanceChange::accountId).toList();
        Map<UUID, Snapshot> snapshots = new HashMap<>();
        jdbc.sql("SELECT id, balance, version FROM accounts WHERE id IN (:ids)")
                .param("ids", ids)
                .query(SNAPSHOT_ROW)
                .list()
                .forEach(row -> snapshots.put(row.id(), new Snapshot(row.balance(), row.version())));

        for (BalanceChange change : changes) {
            Snapshot snapshot = snapshots.get(change.accountId());
            if (change.guarded() && snapshot.balance() + change.change() < 0) {
                throw new InsufficientFundsException(change.accountId());
            }
        }
        for (BalanceChange change : changes) {
            Snapshot snapshot = snapshots.get(change.accountId());
            int updated = jdbc.sql("""
                            UPDATE accounts SET balance = :balance, version = version + 1
                            WHERE id = :id AND version = :version
                            """)
                    .param("balance", Math.addExact(snapshot.balance(), change.change()))
                    .param("id", change.accountId())
                    .param("version", snapshot.version())
                    .update();
            if (updated != 1) {
                throw new OptimisticLockConflictException(change.accountId());
            }
        }
    }

    @Override
    public boolean retriesOnConflict() {
        return true;
    }
}
