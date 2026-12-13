package com.nupurad.ledger.ledger;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LedgerRepository {

    private static final RowMapper<Entry> ENTRY_MAPPER = (rs, rowNum) -> new Entry(
            rs.getObject("id", UUID.class),
            rs.getObject("account_id", UUID.class),
            Direction.valueOf(rs.getString("direction")),
            rs.getLong("amount"),
            rs.getString("currency"));

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public LedgerRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Inserts the journal header and returns its database-assigned creation time. */
    public Instant insertTransaction(UUID id, TransactionType type, TransactionStatus status,
            String currency, long amount, String description) {
        return jdbc.sql("""
                        INSERT INTO transactions (id, type, status, currency, amount, description)
                        VALUES (:id, :type, :status, :currency, :amount, :description)
                        RETURNING created_at
                        """)
                .param("id", id)
                .param("type", type.name())
                .param("status", status.name())
                .param("currency", currency)
                .param("amount", amount)
                .param("description", description)
                .query((rs, rowNum) -> rs.getObject("created_at", OffsetDateTime.class).toInstant())
                .single();
    }

    /** Inserts all of a transaction's entries in one JDBC batch (one round trip). */
    public void insertEntries(UUID transactionId, List<Entry> entries) {
        List<Object[]> rows = entries.stream()
                .map(entry -> new Object[] {
                        entry.id(), transactionId, entry.accountId(),
                        entry.direction().name(), entry.amountMinor(), entry.currency() })
                .toList();
        jdbcTemplate.batchUpdate("""
                INSERT INTO entries (id, transaction_id, account_id, direction, amount, currency)
                VALUES (?, ?, ?, ?, ?, ?)
                """, rows);
    }

    public Optional<PostedTransaction> findTransaction(UUID id) {
        List<Entry> entries = jdbc.sql("""
                        SELECT id, account_id, direction, amount, currency
                        FROM entries WHERE transaction_id = :id
                        ORDER BY direction DESC, id
                        """)
                .param("id", id)
                .query(ENTRY_MAPPER)
                .list();
        return jdbc.sql("""
                        SELECT id, type, status, currency, amount, description, created_at
                        FROM transactions WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, rowNum) -> new PostedTransaction(
                        rs.getObject("id", UUID.class),
                        TransactionType.valueOf(rs.getString("type")),
                        TransactionStatus.valueOf(rs.getString("status")),
                        rs.getString("currency"),
                        rs.getLong("amount"),
                        rs.getString("description"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        entries))
                .optional();
    }
}
