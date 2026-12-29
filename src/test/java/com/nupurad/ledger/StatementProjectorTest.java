package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.ledger.Direction;
import com.nupurad.ledger.ledger.PostedTransaction;
import com.nupurad.ledger.outbox.TransferPostedEvent;
import com.nupurad.ledger.statement.StatementLine;
import com.nupurad.ledger.statement.StatementProjector;
import com.nupurad.ledger.statement.StatementRepository;

import tools.jackson.databind.json.JsonMapper;

/**
 * Kafka delivers at least once, so the projection has to survive seeing the
 * same event twice. No broker here: the events come straight from the outbox,
 * which is what the relay would have published.
 */
class StatementProjectorTest extends IntegrationTest {

    @Autowired
    private StatementProjector projector;

    @Autowired
    private StatementRepository statements;

    @Autowired
    private JsonMapper json;

    @Test
    void anEventBecomesAStatementLine() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        PostedTransaction posted = transfer(cash.id(), alice.id(), 7_500);

        queuedEventsFor(posted.id()).forEach(projector::apply);

        List<StatementLine> statement = statements.findByAccount(alice.id(), 50);
        assertThat(statement).singleElement().satisfies(line -> {
            assertThat(line.transactionId()).isEqualTo(posted.id());
            assertThat(line.direction()).isEqualTo(Direction.CREDIT);
            assertThat(line.amountMinor()).isEqualTo(7_500);
            assertThat(line.counterpartyId()).as("who was on the other side").isEqualTo(cash.id());
            assertThat(line.currency()).isEqualTo("USD");
        });
    }

    @Test
    void redeliveringAnEventChangesNothing() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        PostedTransaction posted = transfer(cash.id(), alice.id(), 1_000);
        TransferPostedEvent event = eventFor(posted.id(), alice.id());

        assertThat(projector.apply(event)).as("first delivery").isTrue();
        assertThat(projector.apply(event)).as("redelivery is ignored").isFalse();
        assertThat(projector.apply(event)).as("and again").isFalse();

        assertThat(statements.findByAccount(alice.id(), 50)).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM processed_events WHERE event_id = :id")
                .param("id", event.eventId()).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theStatementReadsNewestFirst() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        Account bob = open("Bob wallet", AccountType.LIABILITY);
        PostedTransaction topUp = transfer(cash.id(), alice.id(), 10_000);
        PostedTransaction payment = transfer(alice.id(), bob.id(), 2_500);
        queuedEventsFor(topUp.id()).forEach(projector::apply);
        queuedEventsFor(payment.id()).forEach(projector::apply);

        List<StatementLine> statement = statements.findByAccount(alice.id(), 50);

        assertThat(statement).hasSize(2);
        assertThat(statement.getFirst().transactionId()).isEqualTo(payment.id());
        assertThat(statement.getFirst().direction()).isEqualTo(Direction.DEBIT);
        assertThat(statement.getLast().transactionId()).isEqualTo(topUp.id());
    }

    private TransferPostedEvent eventFor(UUID transactionId, UUID accountId) {
        return queuedEventsFor(transactionId).stream()
                .filter(event -> event.accountId().equals(accountId))
                .findFirst()
                .orElseThrow();
    }

    private List<TransferPostedEvent> queuedEventsFor(UUID transactionId) {
        return jdbc.sql("""
                        SELECT payload::text AS payload FROM outbox
                        WHERE payload->'transaction'->>'id' = :id ORDER BY id
                        """)
                .param("id", transactionId.toString())
                .query(String.class)
                .list()
                .stream()
                .map(payload -> json.readValue(payload, TransferPostedEvent.class))
                .toList();
    }
}
