-- Phase 1 schema: accounts, journal transactions and their immutable entries.
-- Money is always BIGINT minor units (cents). Never floating point.

CREATE TABLE accounts (
    id              UUID         PRIMARY KEY,
    name            VARCHAR(200) NOT NULL,
    type            VARCHAR(16)  NOT NULL
                    CHECK (type IN ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    currency        CHAR(3)      NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    -- Stored on the account's normal side: a positive balance is the usual state.
    balance         BIGINT       NOT NULL DEFAULT 0,
    allow_negative  BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT accounts_balance_non_negative CHECK (allow_negative OR balance >= 0)
);

-- Journal header: one row per money movement.
CREATE TABLE transactions (
    id           UUID         PRIMARY KEY,
    type         VARCHAR(16)  NOT NULL CHECK (type IN ('TRANSFER')),
    status       VARCHAR(16)  NOT NULL CHECK (status IN ('POSTED')),
    currency     CHAR(3)      NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    amount       BIGINT       NOT NULL CHECK (amount > 0),
    description  VARCHAR(500),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Postings. Every transaction has at least one debit and one credit,
-- and its debits must equal its credits.
CREATE TABLE entries (
    id              UUID        PRIMARY KEY,
    transaction_id  UUID        NOT NULL REFERENCES transactions (id),
    account_id      UUID        NOT NULL REFERENCES accounts (id),
    direction       VARCHAR(6)  NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount          BIGINT      NOT NULL CHECK (amount > 0),
    currency        CHAR(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX entries_account_created_idx ON entries (account_id, created_at);
CREATE INDEX entries_transaction_idx     ON entries (transaction_id);

-- Entries are append-only: corrections are new transactions, never edits.
CREATE FUNCTION forbid_entry_changes() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'ledger entries are immutable: % is not allowed', TG_OP;
END;
$$;

CREATE TRIGGER entries_immutable
    BEFORE UPDATE OR DELETE ON entries
    FOR EACH ROW EXECUTE FUNCTION forbid_entry_changes();

-- Defence in depth: the application balances every transaction, and the
-- database re-checks it at COMMIT, after all of the transaction's entries exist.
CREATE FUNCTION check_transaction_balanced() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    total_debits  BIGINT;
    total_credits BIGINT;
BEGIN
    SELECT COALESCE(SUM(amount) FILTER (WHERE direction = 'DEBIT'), 0),
           COALESCE(SUM(amount) FILTER (WHERE direction = 'CREDIT'), 0)
      INTO total_debits, total_credits
      FROM entries
     WHERE transaction_id = NEW.transaction_id;

    IF total_debits = 0 OR total_debits <> total_credits THEN
        RAISE EXCEPTION 'transaction % is unbalanced: debits % <> credits %',
            NEW.transaction_id, total_debits, total_credits;
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER entries_balanced
    AFTER INSERT ON entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_transaction_balanced();
