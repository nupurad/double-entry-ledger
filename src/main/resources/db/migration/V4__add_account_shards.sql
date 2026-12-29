-- Phase 4: hot-account sharding. A busy account (a merchant on a sale day) has its
-- balance split across N rows, so concurrent credits land on different rows instead
-- of queueing on one. An account with shard_count = 1 keeps using accounts.balance.

ALTER TABLE accounts
    ADD COLUMN shard_count INT NOT NULL DEFAULT 1
        CONSTRAINT accounts_shard_count_positive CHECK (shard_count >= 1);

-- A sharded account's money lives entirely in account_shards, so its own
-- balance column must stay zero: one place to look, and the invariant
-- checker never has to decide which of the two is authoritative.
ALTER TABLE accounts
    ADD CONSTRAINT accounts_sharded_balance_is_zero CHECK (shard_count = 1 OR balance = 0);

CREATE TABLE account_shards (
    account_id      UUID    NOT NULL REFERENCES accounts (id),
    shard_no        INT     NOT NULL,
    balance         BIGINT  NOT NULL DEFAULT 0,
    version         BIGINT  NOT NULL DEFAULT 0,
    -- Copied from the account: a CHECK constraint cannot read another table.
    allow_negative  BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (account_id, shard_no),
    CONSTRAINT account_shards_shard_no_non_negative CHECK (shard_no >= 0),
    CONSTRAINT account_shards_balance_non_negative CHECK (allow_negative OR balance >= 0)
);
