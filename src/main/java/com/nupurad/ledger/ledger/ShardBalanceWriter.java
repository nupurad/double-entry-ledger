package com.nupurad.ledger.ledger;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Applies balance changes to a sharded account.
 *
 * <p>Credits go to a shard picked at random, so concurrent credits land on
 * different rows instead of queueing on one lock: that is the whole point of
 * sharding a hot merchant account.
 *
 * <p>Debits are harder, because the money is spread out: one shard may not
 * hold enough even when the account does. So a debit tries a single random
 * shard first (one statement, no extra reads) and only if that shard is short
 * falls back to draining shards in order. The fallback never rejects a payment
 * the account can afford, at the cost of touching several rows.
 */
public class ShardBalanceWriter {

    private record ShardRow(int shardNo, long balance) {
    }

    private static final RowMapper<ShardRow> SHARD_ROW =
            (rs, rowNum) -> new ShardRow(rs.getInt("shard_no"), rs.getLong("balance"));

    private final JdbcClient jdbc;

    public ShardBalanceWriter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void apply(BalanceChange change) {
        if (!change.guarded()) {
            // A credit, or a debit on an account allowed to go negative: any shard will do.
            applyToShard(change.accountId(), randomShard(change.shardCount()), change.change());
            return;
        }
        long amount = -change.change();
        int shardNo = randomShard(change.shardCount());
        boolean taken = jdbc.sql("""
                        UPDATE account_shards SET balance = balance - :amount, version = version + 1
                        WHERE account_id = :id AND shard_no = :shardNo AND balance >= :amount
                        """)
                .param("amount", amount)
                .param("id", change.accountId())
                .param("shardNo", shardNo)
                .update() == 1;
        if (!taken) {
            drain(change.accountId(), amount);
        }
    }

    /** Takes {@code amount} from as many shards as it needs, locking them in shard order. */
    private void drain(UUID accountId, long amount) {
        // FOR NO KEY UPDATE in shard order: every drain locks in the same order, so
        // two of them cannot deadlock, and the balances read below cannot change.
        List<ShardRow> shards = jdbc.sql("""
                        SELECT shard_no, balance FROM account_shards
                        WHERE account_id = :id ORDER BY shard_no
                        FOR NO KEY UPDATE
                        """)
                .param("id", accountId)
                .query(SHARD_ROW)
                .list();

        long available = shards.stream().mapToLong(ShardRow::balance).filter(balance -> balance > 0).sum();
        if (available < amount) {
            throw new InsufficientFundsException(accountId);
        }
        long remaining = amount;
        for (ShardRow shard : shards) {
            if (shard.balance() <= 0) {
                continue;
            }
            long take = Math.min(shard.balance(), remaining);
            applyToShard(accountId, shard.shardNo(), -take);
            remaining -= take;
            if (remaining == 0) {
                return;
            }
        }
        throw new IllegalStateException("Shard balances changed while locked for account " + accountId);
    }

    private void applyToShard(UUID accountId, int shardNo, long change) {
        int updated = jdbc.sql("""
                        UPDATE account_shards SET balance = balance + :change, version = version + 1
                        WHERE account_id = :id AND shard_no = :shardNo
                        """)
                .param("change", change)
                .param("id", accountId)
                .param("shardNo", shardNo)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Account " + accountId + " has no shard " + shardNo);
        }
    }

    private static int randomShard(int shardCount) {
        return ThreadLocalRandom.current().nextInt(shardCount);
    }
}
