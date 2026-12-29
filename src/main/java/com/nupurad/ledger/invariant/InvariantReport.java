package com.nupurad.ledger.invariant;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The result of one ledger-wide check. {@code holds} is the headline: true
 * means every rule below passed and no money was created or destroyed.
 *
 * <p>The lists are capped so a badly broken ledger cannot return a huge
 * response; the matching counts are always complete.
 */
public record InvariantReport(
        Instant checkedAt,
        long durationMillis,
        boolean holds,
        long accountsChecked,
        long transactionsChecked,
        long entriesChecked,
        long totalDebits,
        long totalCredits,
        long driftedAccountCount,
        List<AccountDrift> driftedAccounts,
        long unbalancedTransactionCount,
        List<UUID> unbalancedTransactions,
        long accountsWithMissingShardsCount,
        List<UUID> accountsWithMissingShards) {
}
