-- Phase 2: idempotency keys. One row per key, written in the same database
-- transaction as the transfer it protects, so a key and its outcome always
-- commit together. A retry with the same key replays the stored response.

CREATE TABLE idempotency_keys (
    idempotency_key  VARCHAR(255) PRIMARY KEY,
    -- SHA-256 (hex) of the request body: the same key with a different body is rejected.
    request_hash     CHAR(64)     NOT NULL,
    -- The response first sent for this key: a success or a business error (4xx).
    response_status  SMALLINT,
    response_body    TEXT,
    -- Set when the request posted a transaction.
    transaction_id   UUID         REFERENCES transactions (id),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);
