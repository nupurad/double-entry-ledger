package com.nupurad.ledger.outbox;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OutboxRepository {

    private static final RowMapper<OutboxRecord> RECORD = (rs, rowNum) -> new OutboxRecord(
            rs.getLong("id"),
            rs.getObject("event_id", UUID.class),
            rs.getString("event_type"),
            rs.getObject("aggregate_id", UUID.class),
            rs.getString("payload"));

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public OutboxRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Queues events in one batch. Must run in the caller's transaction. */
    public void insert(List<PendingEvent> events) {
        List<Object[]> rows = events.stream()
                .map(event -> new Object[] {
                        event.eventId(), event.eventType(), event.aggregateId(), event.payload() })
                .toList();
        jdbcTemplate.batchUpdate("""
                INSERT INTO outbox (event_id, event_type, aggregate_id, payload)
                VALUES (?, ?, ?, CAST(? AS jsonb))
                """, rows);
    }

    /**
     * Claims the next batch of unpublished events, oldest first.
     *
     * <p>{@code FOR UPDATE SKIP LOCKED} is what lets a second relay instance run
     * safely during a deploy: it steps over rows another relay already holds
     * instead of waiting behind them.
     */
    public List<OutboxRecord> claimBatch(int batchSize) {
        return jdbc.sql("""
                        SELECT id, event_id, event_type, aggregate_id, payload::text AS payload
                        FROM outbox
                        WHERE published_at IS NULL
                        ORDER BY id
                        LIMIT :batchSize
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("batchSize", batchSize)
                .query(RECORD)
                .list();
    }

    public void markPublished(List<Long> ids) {
        jdbc.sql("UPDATE outbox SET published_at = now() WHERE id IN (:ids)")
                .param("ids", ids)
                .update();
    }

    /** How far the relay is behind. Cheap: the partial index only covers unpublished rows. */
    public long countUnpublished() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL")
                .query(Long.class)
                .single();
    }

    /** One row waiting to be published. */
    public record PendingEvent(UUID eventId, String eventType, UUID aggregateId, String payload) {
    }
}
