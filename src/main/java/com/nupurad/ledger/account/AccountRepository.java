package com.nupurad.ledger.account;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    /**
     * A sharded account's money lives in account_shards, so its balance is the
     * sum of those rows; every other account uses its own balance column.
     */
    private static final String EFFECTIVE_BALANCE = """
            CASE WHEN a.shard_count = 1 THEN a.balance
                 ELSE COALESCE((SELECT SUM(s.balance) FROM account_shards s WHERE s.account_id = a.id), 0)
            END
            """;

    private static final RowMapper<Account> ACCOUNT = (rs, rowNum) -> new Account(
            rs.getObject("id", UUID.class),
            rs.getString("name"),
            AccountType.valueOf(rs.getString("type")),
            rs.getString("currency"),
            rs.getLong("balance"),
            rs.getBoolean("allow_negative"),
            rs.getInt("shard_count"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<AccountRef> ACCOUNT_REF = (rs, rowNum) -> new AccountRef(
            rs.getObject("id", UUID.class),
            AccountType.valueOf(rs.getString("type")),
            rs.getString("currency"),
            rs.getBoolean("allow_negative"),
            rs.getInt("shard_count"));

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insert(UUID id, String name, AccountType type, String currency, boolean allowNegative,
            int shardCount) {
        jdbc.sql("""
                        INSERT INTO accounts (id, name, type, currency, allow_negative, shard_count)
                        VALUES (:id, :name, :type, :currency, :allowNegative, :shardCount)
                        """)
                .param("id", id)
                .param("name", name)
                .param("type", type.name())
                .param("currency", currency)
                .param("allowNegative", allowNegative)
                .param("shardCount", shardCount)
                .update();
        if (shardCount > 1) {
            insertShards(id, shardCount, allowNegative);
        }
        return id;
    }

    /** Creates shard rows 0..shardCount-1, all empty. */
    private void insertShards(UUID accountId, int shardCount, boolean allowNegative) {
        jdbc.sql("""
                        INSERT INTO account_shards (account_id, shard_no, balance, allow_negative)
                        SELECT :id, shard_no, 0, :allowNegative
                        FROM generate_series(0, :lastShard) AS shard_no
                        """)
                .param("id", accountId)
                .param("allowNegative", allowNegative)
                .param("lastShard", shardCount - 1)
                .update();
    }

    /**
     * Splits an existing account across {@code shardCount} rows, moving its whole
     * balance into shard 0. Runs in the caller's transaction and locks the account
     * row first, so a transfer in flight cannot write to the balance being moved.
     *
     * @return the account as it now stands
     */
    public Account shard(UUID accountId, int shardCount) {
        Account locked = jdbc.sql("""
                        SELECT a.id, a.name, a.type, a.currency, a.balance, a.allow_negative, a.shard_count,
                               a.created_at
                        FROM accounts a WHERE a.id = :id FOR NO KEY UPDATE
                        """)
                .param("id", accountId)
                .query(ACCOUNT)
                .optional()
                .orElseThrow(() -> new AccountNotFoundException(accountId));
        if (locked.sharded()) {
            throw new AccountAlreadyShardedException(accountId, locked.shardCount());
        }

        insertShards(accountId, shardCount, locked.allowNegative());
        jdbc.sql("UPDATE account_shards SET balance = :balance WHERE account_id = :id AND shard_no = 0")
                .param("balance", locked.balance())
                .param("id", accountId)
                .update();
        jdbc.sql("UPDATE accounts SET balance = 0, shard_count = :shardCount, version = version + 1 WHERE id = :id")
                .param("shardCount", shardCount)
                .param("id", accountId)
                .update();
        return new Account(locked.id(), locked.name(), locked.type(), locked.currency(), locked.balance(),
                locked.allowNegative(), shardCount, locked.createdAt());
    }

    public Optional<Account> findById(UUID id) {
        return jdbc.sql("""
                        SELECT a.id, a.name, a.type, a.currency, %s AS balance, a.allow_negative, a.shard_count,
                               a.created_at
                        FROM accounts a WHERE a.id = :id
                        """.formatted(EFFECTIVE_BALANCE))
                .param("id", id)
                .query(ACCOUNT)
                .optional();
    }

    /** What posting needs, without summing any shards. */
    public List<AccountRef> findRefsById(Collection<UUID> ids) {
        return jdbc.sql("""
                        SELECT a.id, a.type, a.currency, a.allow_negative, a.shard_count
                        FROM accounts a WHERE a.id IN (:ids)
                        """)
                .param("ids", ids)
                .query(ACCOUNT_REF)
                .list();
    }
}
