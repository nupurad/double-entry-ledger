package com.nupurad.ledger.account;

import java.util.UUID;

/**
 * What posting a transaction needs to know about an account. Deliberately
 * without a balance: on the hot path there is no reason to sum a sharded
 * account's rows, because each strategy decides funding with its own SQL.
 */
public record AccountRef(UUID id, AccountType type, String currency, boolean allowNegative, int shardCount) {
}
