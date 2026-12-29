-- Phase 5: the transactional outbox and the statement read model it feeds.
--
-- A transfer must update the ledger AND tell other services about it, and no
-- transaction spans Postgres and Kafka. Writing the event to this table in the
-- same transaction as the entries makes the two atomic: either both happen or
-- neither does. A relay then moves rows to Kafka afterwards.

CREATE TABLE outbox (
    -- Serial, not UUID: the relay publishes in this order, so per-key ordering
    -- is the order the events were written.
    id            BIGSERIAL    PRIMARY KEY,
    event_id      UUID         NOT NULL UNIQUE,
    event_type    VARCHAR(64)  NOT NULL,
    -- The account this event is about, and the Kafka message key, so every
    -- event for one account lands on one partition and stays in order.
    aggregate_id  UUID         NOT NULL,
    payload       JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ
);

-- Partial index: the relay's poll only ever scans rows still waiting, so the
-- published history can grow without slowing it down.
CREATE INDEX outbox_unpublished_idx ON outbox (id) WHERE published_at IS NULL;

-- Kafka delivers at least once, so a consumer can see the same event twice.
-- Recording the event id in the same transaction as the consumer's own write
-- turns at-least-once delivery into exactly-once effects.
CREATE TABLE processed_events (
    consumer      VARCHAR(64)  NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

-- A read model built only from the events: one row per account per transaction,
-- with the counterparty resolved, which the ledger tables cannot answer without
-- joining both sides of every transaction. In production this would belong to a
-- separate service with its own database; here it shares one to stay runnable.
CREATE TABLE account_statement (
    account_id       UUID         NOT NULL,
    transaction_id   UUID         NOT NULL,
    direction        VARCHAR(6)   NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount           BIGINT       NOT NULL CHECK (amount > 0),
    currency         CHAR(3)      NOT NULL,
    counterparty_id  UUID,
    description      VARCHAR(500),
    posted_at        TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (account_id, transaction_id)
);

CREATE INDEX account_statement_feed_idx ON account_statement (account_id, posted_at DESC, transaction_id);
