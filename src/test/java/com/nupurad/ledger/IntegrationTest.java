package com.nupurad.ledger;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountService;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.account.OpenAccountRequest;
import com.nupurad.ledger.ledger.PostedTransaction;
import com.nupurad.ledger.transfer.TransferRequest;
import com.nupurad.ledger.transfer.TransferService;

/**
 * Shared setup and helpers for tests that call the services directly.
 *
 * <p>The relay and the Kafka listener are off here, so these tests need no
 * broker and queued events stay in the outbox where they can be asserted on.
 * {@code EventPipelineTest} turns both back on with a real Kafka.
 */
@SpringBootTest(properties = {
        "ledger.outbox.relay-enabled=false",
        "spring.kafka.listener.auto-startup=false" })
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

    @Autowired
    protected AccountService accountService;

    @Autowired
    protected TransferService transferService;

    @Autowired
    protected JdbcClient jdbc;

    protected Account open(String name, AccountType type) {
        return open(name, type, "USD");
    }

    protected Account open(String name, AccountType type, String currency) {
        return accountService.open(new OpenAccountRequest(name, type, currency, false, null));
    }

    /** Opens an account whose balance is split across {@code shardCount} rows. */
    protected Account openSharded(String name, AccountType type, int shardCount) {
        return accountService.open(new OpenAccountRequest(name, type, "USD", false, shardCount));
    }

    protected PostedTransaction transfer(UUID from, UUID to, long amountMinor) {
        return transferService.transfer(new TransferRequest(from, to, amountMinor, "USD", null));
    }

    /** The stored balance column. */
    protected long balance(UUID accountId) {
        return accountService.get(accountId).balance();
    }

    /** The balance recomputed from the account's entries, on its normal side. */
    protected long balanceFromEntries(UUID accountId) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(
                                 CASE WHEN e.direction = CASE WHEN a.type IN ('ASSET', 'EXPENSE')
                                                              THEN 'DEBIT' ELSE 'CREDIT' END
                                      THEN e.amount ELSE -e.amount END), 0)
                        FROM accounts a
                        LEFT JOIN entries e ON e.account_id = a.id
                        WHERE a.id = :id
                        """)
                .param("id", accountId)
                .query(Long.class)
                .single();
    }

    protected long entryCount(UUID accountId) {
        return jdbc.sql("SELECT count(*) FROM entries WHERE account_id = :id")
                .param("id", accountId)
                .query(Long.class)
                .single();
    }
}
