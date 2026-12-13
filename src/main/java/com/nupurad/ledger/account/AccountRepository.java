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

    private static final String COLUMNS = "id, name, type, currency, balance, allow_negative, created_at";

    private static final RowMapper<Account> ROW_MAPPER = (rs, rowNum) -> new Account(
            rs.getObject("id", UUID.class),
            rs.getString("name"),
            AccountType.valueOf(rs.getString("type")),
            rs.getString("currency"),
            rs.getLong("balance"),
            rs.getBoolean("allow_negative"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Account insert(UUID id, String name, AccountType type, String currency, boolean allowNegative) {
        return jdbc.sql("""
                        INSERT INTO accounts (id, name, type, currency, allow_negative)
                        VALUES (:id, :name, :type, :currency, :allowNegative)
                        RETURNING %s
                        """.formatted(COLUMNS))
                .param("id", id)
                .param("name", name)
                .param("type", type.name())
                .param("currency", currency)
                .param("allowNegative", allowNegative)
                .query(ROW_MAPPER)
                .single();
    }

    public Optional<Account> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE id = :id")
                .param("id", id)
                .query(ROW_MAPPER)
                .optional();
    }

    public List<Account> findAllById(Collection<UUID> ids) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE id IN (:ids)")
                .param("ids", ids)
                .query(ROW_MAPPER)
                .list();
    }

    /**
     * Adds {@code change} to the balance in one atomic statement. With
     * {@code guardAgainstNegative}, the update only happens if the result stays
     * at or above zero: Postgres locks the row and re-checks the WHERE clause
     * against the latest committed balance, so two concurrent debits can never
     * both overdraw the account.
     *
     * @return false if the guard stopped the update (insufficient funds)
     */
    public boolean applyBalanceChange(UUID id, long change, boolean guardAgainstNegative) {
        String sql = guardAgainstNegative
                ? "UPDATE accounts SET balance = balance + :change WHERE id = :id AND balance + :change >= 0"
                : "UPDATE accounts SET balance = balance + :change WHERE id = :id";
        return jdbc.sql(sql)
                .param("change", change)
                .param("id", id)
                .update() == 1;
    }
}
