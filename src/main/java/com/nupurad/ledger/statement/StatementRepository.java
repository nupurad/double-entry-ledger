package com.nupurad.ledger.statement;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.nupurad.ledger.ledger.Direction;
import com.nupurad.ledger.outbox.TransferPostedEvent;

@Repository
public class StatementRepository {

    private static final RowMapper<StatementLine> LINE = (rs, rowNum) -> new StatementLine(
            rs.getObject("transaction_id", UUID.class),
            Direction.valueOf(rs.getString("direction")),
            rs.getLong("amount"),
            rs.getString("currency"),
            rs.getObject("counterparty_id", UUID.class),
            rs.getString("description"),
            rs.getObject("posted_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    public StatementRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records that {@code consumer} has handled this event.
     *
     * @return false if it had already handled it, so the work must be skipped
     */
    public boolean claimEvent(String consumer, UUID eventId) {
        return jdbc.sql("""
                        INSERT INTO processed_events (consumer, event_id) VALUES (:consumer, :eventId)
                        ON CONFLICT (consumer, event_id) DO NOTHING
                        """)
                .param("consumer", consumer)
                .param("eventId", eventId)
                .update() == 1;
    }

    public void append(TransferPostedEvent event) {
        jdbc.sql("""
                        INSERT INTO account_statement (account_id, transaction_id, direction, amount, currency,
                                                       counterparty_id, description, posted_at)
                        VALUES (:accountId, :transactionId, :direction, :amount, :currency,
                                :counterpartyId, :description, :postedAt)
                        ON CONFLICT (account_id, transaction_id) DO NOTHING
                        """)
                .param("accountId", event.accountId())
                .param("transactionId", event.transaction().id())
                .param("direction", event.direction().name())
                .param("amount", event.amountMinor())
                .param("currency", event.currency())
                .param("counterpartyId", event.counterpartyId())
                .param("description", event.transaction().description())
                .param("postedAt", OffsetDateTime.ofInstant(event.occurredAt(), java.time.ZoneOffset.UTC))
                .update();
    }

    public List<StatementLine> findByAccount(UUID accountId, int limit) {
        return jdbc.sql("""
                        SELECT transaction_id, direction, amount, currency, counterparty_id, description, posted_at
                        FROM account_statement
                        WHERE account_id = :accountId
                        ORDER BY posted_at DESC, transaction_id DESC
                        LIMIT :limit
                        """)
                .param("accountId", accountId)
                .param("limit", limit)
                .query(LINE)
                .list();
    }
}
