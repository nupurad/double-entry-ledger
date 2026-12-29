package com.nupurad.ledger.invariant;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Proves the whole ledger still adds up. Four rules:
 *
 * <ol>
 * <li>Total debits equal total credits across every entry ever written.</li>
 * <li>Every single transaction's debits equal its credits.</li>
 * <li>Every account's stored balance equals the sum of its entries, on the
 * account's normal side. For a sharded account, "stored" is the sum of its shards.</li>
 * <li>Every sharded account still has all of its shard rows.</li>
 * </ol>
 *
 * <p>The check runs in one REPEATABLE READ transaction, so it reads a single
 * consistent snapshot of the ledger. Without that, a transfer committing
 * between two of these queries would look like drift: balances would be read
 * after it and entries before it. It takes no locks, so transfers keep running
 * while it works.
 */
@Service
public class InvariantChecker {

    /** Most rows of each kind to return; the counts alongside them are complete. */
    private static final int SAMPLE_LIMIT = 100;

    private static final Logger log = LoggerFactory.getLogger(InvariantChecker.class);

    private record Totals(long debits, long credits, long entries) {
    }

    private record Counts(long accounts, long transactions) {
    }

    private record DriftRow(UUID id, String name, long stored, long derived, long total) {
    }

    private record IdRow(UUID id, long total) {
    }

    private static final RowMapper<DriftRow> DRIFT = (rs, rowNum) -> new DriftRow(
            rs.getObject("id", UUID.class), rs.getString("name"),
            rs.getLong("stored_balance"), rs.getLong("derived_balance"), rs.getLong("drifted_total"));

    private static final RowMapper<IdRow> ID_ROW =
            (rs, rowNum) -> new IdRow(rs.getObject("id", UUID.class), rs.getLong("matching_total"));

    private final JdbcClient jdbc;
    private final AtomicLong lastDriftedAccounts = new AtomicLong();
    private final AtomicLong lastUnbalancedTransactions = new AtomicLong();

    public InvariantChecker(JdbcClient jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        Gauge.builder("ledger.invariant.drifted.accounts", lastDriftedAccounts, AtomicLong::doubleValue)
                .description("Accounts whose stored balance disagreed with their entries at the last check")
                .register(registry);
        Gauge.builder("ledger.invariant.unbalanced.transactions", lastUnbalancedTransactions,
                        AtomicLong::doubleValue)
                .description("Transactions whose debits did not equal their credits at the last check")
                .register(registry);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public InvariantReport check() {
        Instant startedAt = Instant.now();

        Totals totals = jdbc.sql("""
                        SELECT COALESCE(SUM(amount) FILTER (WHERE direction = 'DEBIT'), 0)  AS debits,
                               COALESCE(SUM(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS credits,
                               COUNT(*) AS entries
                        FROM entries
                        """)
                .query((rs, rowNum) -> new Totals(rs.getLong("debits"), rs.getLong("credits"), rs.getLong("entries")))
                .single();

        Counts counts = jdbc.sql("""
                        SELECT (SELECT COUNT(*) FROM accounts) AS accounts,
                               (SELECT COUNT(*) FROM transactions) AS transactions
                        """)
                .query((rs, rowNum) -> new Counts(rs.getLong("accounts"), rs.getLong("transactions")))
                .single();

        List<DriftRow> drift = jdbc.sql("""
                        WITH stored AS (
                            SELECT a.id, a.name,
                                   CASE WHEN a.type IN ('ASSET', 'EXPENSE') THEN 'DEBIT' ELSE 'CREDIT' END
                                       AS normal_side,
                                   CASE WHEN a.shard_count = 1 THEN a.balance
                                        ELSE COALESCE((SELECT SUM(s.balance) FROM account_shards s
                                                       WHERE s.account_id = a.id), 0)
                                   END AS stored_balance
                            FROM accounts a
                        ),
                        compared AS (
                            SELECT s.id, s.name, s.stored_balance,
                                   COALESCE(SUM(CASE WHEN e.direction = s.normal_side
                                                     THEN e.amount ELSE -e.amount END), 0) AS derived_balance
                            FROM stored s LEFT JOIN entries e ON e.account_id = s.id
                            GROUP BY s.id, s.name, s.stored_balance
                        )
                        SELECT id, name, stored_balance, derived_balance, COUNT(*) OVER () AS drifted_total
                        FROM compared
                        WHERE stored_balance <> derived_balance
                        ORDER BY id
                        LIMIT :limit
                        """)
                .param("limit", SAMPLE_LIMIT)
                .query(DRIFT)
                .list();

        List<IdRow> unbalanced = jdbc.sql("""
                        SELECT transaction_id AS id, COUNT(*) OVER () AS matching_total
                        FROM entries
                        GROUP BY transaction_id
                        HAVING COALESCE(SUM(amount) FILTER (WHERE direction = 'DEBIT'), 0)
                            <> COALESCE(SUM(amount) FILTER (WHERE direction = 'CREDIT'), 0)
                        ORDER BY transaction_id
                        LIMIT :limit
                        """)
                .param("limit", SAMPLE_LIMIT)
                .query(ID_ROW)
                .list();

        List<IdRow> missingShards = jdbc.sql("""
                        SELECT a.id, COUNT(*) OVER () AS matching_total
                        FROM accounts a
                        WHERE a.shard_count > 1
                          AND (SELECT COUNT(*) FROM account_shards s WHERE s.account_id = a.id) <> a.shard_count
                        ORDER BY a.id
                        LIMIT :limit
                        """)
                .param("limit", SAMPLE_LIMIT)
                .query(ID_ROW)
                .list();

        // COUNT(*) OVER () is computed before LIMIT, so each total covers every matching row,
        // not just the sample returned.
        long driftedCount = drift.isEmpty() ? 0 : drift.getFirst().total();
        long unbalancedCount = unbalanced.isEmpty() ? 0 : unbalanced.getFirst().total();
        long missingShardCount = missingShards.isEmpty() ? 0 : missingShards.getFirst().total();
        lastDriftedAccounts.set(driftedCount);
        lastUnbalancedTransactions.set(unbalancedCount);

        boolean holds = totals.debits() == totals.credits()
                && driftedCount == 0 && unbalancedCount == 0 && missingShardCount == 0;

        InvariantReport report = new InvariantReport(
                startedAt,
                Duration.between(startedAt, Instant.now()).toMillis(),
                holds,
                counts.accounts(), counts.transactions(), totals.entries(),
                totals.debits(), totals.credits(),
                driftedCount,
                drift.stream().map(row -> new AccountDrift(row.id(), row.name(), row.stored(), row.derived()))
                        .toList(),
                unbalancedCount, unbalanced.stream().map(IdRow::id).toList(),
                missingShardCount, missingShards.stream().map(IdRow::id).toList());

        if (holds) {
            log.info("Invariants hold: {} accounts, {} transactions, {} entries, {} debits = {} credits ({} ms)",
                    report.accountsChecked(), report.transactionsChecked(), report.entriesChecked(),
                    report.totalDebits(), report.totalCredits(), report.durationMillis());
        }
        else {
            log.error("INVARIANT VIOLATION: {} drifted accounts, {} unbalanced transactions, "
                            + "{} accounts missing shards, debits {} vs credits {}",
                    driftedCount, unbalancedCount, missingShardCount, totals.debits(), totals.credits());
        }
        return report;
    }
}
