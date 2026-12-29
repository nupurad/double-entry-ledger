-- Phase 3: a version number per account, bumped on every balance change.
-- The OPTIMISTIC strategy only writes if the version is unchanged since it read the row.
ALTER TABLE accounts ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
