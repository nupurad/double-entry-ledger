package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountService;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.account.OpenAccountRequest;
import com.nupurad.ledger.ledger.Direction;
import com.nupurad.ledger.ledger.PostedTransaction;
import com.nupurad.ledger.statement.StatementLine;
import com.nupurad.ledger.statement.StatementRepository;
import com.nupurad.ledger.transfer.TransferRequest;
import com.nupurad.ledger.transfer.TransferService;

/**
 * The whole path end to end against a real broker: post a transfer, the relay
 * publishes the queued events to Kafka, the listener consumes them, and the
 * statement read model catches up. The only test that needs a broker.
 */
@SpringBootTest
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class })
class EventPipelineTest {

    private static final Duration CATCH_UP = Duration.ofSeconds(30);

    @Autowired
    private AccountService accounts;

    @Autowired
    private TransferService transfers;

    @Autowired
    private StatementRepository statements;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aTransferTravelsThroughKafkaIntoTheStatement() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        Account bob = open("Bob wallet", AccountType.LIABILITY);

        PostedTransaction topUp = transfer(cash.id(), alice.id(), 10_000);
        PostedTransaction payment = transfer(alice.id(), bob.id(), 2_500);

        await("Alice's statement").atMost(CATCH_UP)
                .untilAsserted(() -> assertThat(statements.findByAccount(alice.id(), 50)).hasSize(2));

        List<StatementLine> statement = statements.findByAccount(alice.id(), 50);
        assertThat(statement).extracting(StatementLine::transactionId)
                .containsExactly(payment.id(), topUp.id());
        assertThat(statement.getFirst().direction()).isEqualTo(Direction.DEBIT);
        assertThat(statement.getFirst().counterpartyId()).isEqualTo(bob.id());

        await("Bob's statement").atMost(CATCH_UP)
                .untilAsserted(() -> assertThat(statements.findByAccount(bob.id(), 50)).hasSize(1));
        assertThat(statements.findByAccount(bob.id(), 50).getFirst().direction()).isEqualTo(Direction.CREDIT);
    }

    @Test
    void theRelayDrainsTheOutboxAndMarksWhatItSent() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account merchant = open("Merchant wallet", AccountType.LIABILITY);
        for (int i = 0; i < 25; i++) {
            transfer(cash.id(), merchant.id(), 40);
        }

        await("the outbox to drain").atMost(CATCH_UP)
                .untilAsserted(() -> assertThat(unpublishedEvents()).isZero());

        // Published rows are kept, not deleted: an auditable record of what was sent.
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NOT NULL")
                .query(Long.class).single()).isGreaterThanOrEqualTo(50);

        await("the statement").atMost(CATCH_UP).untilAsserted(
                () -> assertThat(statements.findByAccount(merchant.id(), 100)).hasSize(25));
    }

    private long unpublishedEvents() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single();
    }

    private Account open(String name, AccountType type) {
        return accounts.open(new OpenAccountRequest(name, type, "USD", false, null));
    }

    private PostedTransaction transfer(UUID from, UUID to, long amountMinor) {
        return transfers.transfer(new TransferRequest(from, to, amountMinor, "USD", null));
    }
}
