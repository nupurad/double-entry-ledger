package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.invariant.InvariantChecker;
import com.nupurad.ledger.invariant.InvariantReport;

/**
 * The checker must pass on a ledger the application built, and catch
 * corruption introduced behind the application's back. Each corrupting test
 * repairs the ledger afterwards, since every test in this context shares one
 * database and the check covers all of it.
 */
class InvariantCheckerTest extends IntegrationTest {

    @Autowired
    private InvariantChecker checker;

    @Test
    void ledgerBuiltThroughTheApiPassesEveryRule() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        Account merchant = openSharded("Hot merchant", AccountType.LIABILITY, 4);
        transfer(cash.id(), alice.id(), 10_000);
        transfer(alice.id(), merchant.id(), 2_500);
        transfer(merchant.id(), alice.id(), 500);

        InvariantReport report = checker.check();

        assertThat(report.holds()).as("report: %s", report).isTrue();
        assertThat(report.totalDebits()).isEqualTo(report.totalCredits()).isPositive();
        assertThat(report.driftedAccountCount()).isZero();
        assertThat(report.unbalancedTransactionCount()).isZero();
        assertThat(report.accountsWithMissingShardsCount()).isZero();
        assertThat(report.accountsChecked()).isGreaterThanOrEqualTo(3);
        assertThat(report.entriesChecked()).isGreaterThanOrEqualTo(6);
    }

    @Test
    void detectsABalanceChangedBehindTheApplicationsBack() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account victim = open("Tampered wallet", AccountType.LIABILITY);
        transfer(cash.id(), victim.id(), 1_000);

        setStoredBalance(victim.id(), 1_250);
        try {
            InvariantReport report = checker.check();

            assertThat(report.holds()).isFalse();
            assertThat(report.driftedAccountCount()).isEqualTo(1);
            assertThat(report.driftedAccounts()).singleElement().satisfies(drift -> {
                assertThat(drift.accountId()).isEqualTo(victim.id());
                assertThat(drift.storedBalance()).isEqualTo(1_250);
                assertThat(drift.derivedBalance()).as("entries are the truth").isEqualTo(1_000);
                assertThat(drift.difference()).isEqualTo(250);
            });
            // Entries themselves were untouched, so the books still balance overall.
            assertThat(report.totalDebits()).isEqualTo(report.totalCredits());
        }
        finally {
            setStoredBalance(victim.id(), 1_000);
        }
        assertThat(checker.check().holds()).isTrue();
    }

    @Test
    void detectsAShardRowThatWentMissing() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account merchant = openSharded("Merchant losing a shard", AccountType.LIABILITY, 4);
        transfer(cash.id(), merchant.id(), 400);

        // Remove an empty shard: the balance still adds up, so only the shard rule can catch it.
        Integer removed = jdbc.sql("""
                        DELETE FROM account_shards WHERE account_id = :id AND balance = 0
                        AND shard_no = (SELECT MAX(shard_no) FROM account_shards
                                        WHERE account_id = :id AND balance = 0)
                        RETURNING shard_no
                        """)
                .param("id", merchant.id())
                .query(Integer.class)
                .single();
        try {
            InvariantReport report = checker.check();

            assertThat(report.holds()).isFalse();
            assertThat(report.accountsWithMissingShardsCount()).isEqualTo(1);
            assertThat(report.accountsWithMissingShards()).containsExactly(merchant.id());
            assertThat(report.driftedAccountCount()).as("an empty shard holds no money").isZero();
        }
        finally {
            jdbc.sql("""
                            INSERT INTO account_shards (account_id, shard_no, balance, allow_negative)
                            VALUES (:id, :shardNo, 0, false)
                            """)
                    .param("id", merchant.id()).param("shardNo", removed).update();
        }
        assertThat(checker.check().holds()).isTrue();
    }

    @Test
    void detectsAnUnbalancedTransactionWrittenWithTheSafetyNetOff() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        UUID transactionId = UUID.randomUUID();

        // The database normally refuses this (the deferred entries_balanced trigger),
        // so corruption has to be staged with that safeguard switched off.
        withLedgerTriggersDisabled(() -> {
            jdbc.sql("""
                    INSERT INTO transactions (id, type, status, currency, amount)
                    VALUES (:id, 'TRANSFER', 'POSTED', 'USD', 100)
                    """).param("id", transactionId).update();
            jdbc.sql("""
                    INSERT INTO entries (id, transaction_id, account_id, direction, amount, currency)
                    VALUES (:e1, :tx, :cash, 'DEBIT', 100, 'USD'),
                           (:e2, :tx, :alice, 'CREDIT', 90, 'USD')
                    """)
                    .param("e1", UUID.randomUUID()).param("e2", UUID.randomUUID())
                    .param("tx", transactionId).param("cash", cash.id()).param("alice", alice.id())
                    .update();
        });
        try {
            InvariantReport report = checker.check();

            assertThat(report.holds()).isFalse();
            assertThat(report.unbalancedTransactionCount()).isEqualTo(1);
            assertThat(report.unbalancedTransactions()).containsExactly(transactionId);
            assertThat(report.totalDebits() - report.totalCredits()).isEqualTo(10);
        }
        finally {
            withLedgerTriggersDisabled(() -> {
                jdbc.sql("DELETE FROM entries WHERE transaction_id = :id").param("id", transactionId).update();
                jdbc.sql("DELETE FROM transactions WHERE id = :id").param("id", transactionId).update();
            });
        }
        assertThat(checker.check().holds()).isTrue();
    }

    private void setStoredBalance(UUID accountId, long balance) {
        jdbc.sql("UPDATE accounts SET balance = :balance WHERE id = :id")
                .param("balance", balance).param("id", accountId).update();
    }

    /** Turns off the entries table's own safeguards so a test can stage corruption. */
    private void withLedgerTriggersDisabled(Runnable work) {
        jdbc.sql("ALTER TABLE entries DISABLE TRIGGER entries_balanced").update();
        jdbc.sql("ALTER TABLE entries DISABLE TRIGGER entries_immutable").update();
        try {
            work.run();
        }
        finally {
            jdbc.sql("ALTER TABLE entries ENABLE TRIGGER entries_balanced").update();
            jdbc.sql("ALTER TABLE entries ENABLE TRIGGER entries_immutable").update();
        }
    }
}
