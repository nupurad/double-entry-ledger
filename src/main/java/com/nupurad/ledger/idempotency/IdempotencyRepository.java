package com.nupurad.ledger.idempotency;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class IdempotencyRepository {

    private final JdbcClient jdbc;

    public IdempotencyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Tries to claim a key for this request. If another transaction is
     * currently holding the same key, Postgres makes this INSERT wait until
     * that transaction ends: if it committed, the claim fails (and the caller
     * replays its response); if it rolled back, this claim succeeds.
     *
     * @return true if this request now owns the key
     */
    public boolean claim(String key, String requestHash) {
        return jdbc.sql("""
                        INSERT INTO idempotency_keys (idempotency_key, request_hash)
                        VALUES (:key, :hash)
                        ON CONFLICT (idempotency_key) DO NOTHING
                        """)
                .param("key", key)
                .param("hash", requestHash)
                .update() == 1;
    }

    public void complete(String key, StoredResponse response) {
        jdbc.sql("""
                        UPDATE idempotency_keys
                        SET response_status = :status, response_body = :body, transaction_id = :transactionId
                        WHERE idempotency_key = :key
                        """)
                .param("status", response.status())
                .param("body", response.body())
                .param("transactionId", response.transactionId())
                .param("key", key)
                .update();
    }

    public Optional<IdempotencyRecord> find(String key) {
        return jdbc.sql("""
                        SELECT request_hash, response_status, response_body, transaction_id
                        FROM idempotency_keys WHERE idempotency_key = :key
                        """)
                .param("key", key)
                .query((rs, rowNum) -> new IdempotencyRecord(
                        rs.getString("request_hash"),
                        new StoredResponse(
                                rs.getInt("response_status"),
                                rs.getString("response_body"),
                                rs.getObject("transaction_id", UUID.class))))
                .optional();
    }
}
