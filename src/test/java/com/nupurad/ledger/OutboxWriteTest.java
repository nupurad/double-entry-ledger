package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.ledger.Direction;
import com.nupurad.ledger.ledger.InsufficientFundsException;
import com.nupurad.ledger.ledger.PostedTransaction;
import com.nupurad.ledger.outbox.TransferPostedEvent;

import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox is written in the same database transaction as the entries, so a
 * transfer and the news of it are all-or-nothing. There is no window where
 * money moved and nobody was told, or where an event announced a transfer that
 * never committed.
 */
class OutboxWriteTest extends IntegrationTest {

    @Autowired
    private JsonMapper json;

    @Test
    void aTransferQueuesOneEventPerAccount() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);

        PostedTransaction posted = transfer(cash.id(), alice.id(), 10_000);

        List<TransferPostedEvent> events = eventsFor(posted.id());
        assertThat(events).hasSize(2);

        TransferPostedEvent cashEvent = eventFor(events, cash.id());
        assertThat(cashEvent.direction()).isEqualTo(Direction.DEBIT);
        assertThat(cashEvent.amountMinor()).isEqualTo(10_000);
        assertThat(cashEvent.counterpartyId()).isEqualTo(alice.id());
        assertThat(cashEvent.currency()).isEqualTo("USD");

        TransferPostedEvent aliceEvent = eventFor(events, alice.id());
        assertThat(aliceEvent.direction()).isEqualTo(Direction.CREDIT);
        assertThat(aliceEvent.counterpartyId()).isEqualTo(cash.id());
        assertThat(aliceEvent.eventId()).isNotEqualTo(cashEvent.eventId());
    }

    @Test
    void theEventCarriesTheWholeTransactionSoConsumersNeedNoCallback() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);

        PostedTransaction posted = transfer(cash.id(), alice.id(), 2_500);

        TransferPostedEvent event = eventsFor(posted.id()).getFirst();
        assertThat(event.transaction().id()).isEqualTo(posted.id());
        assertThat(event.transaction().status()).isEqualTo("POSTED");
        assertThat(event.transaction().amountMinor()).isEqualTo(2_500);
        assertThat(event.transaction().postedAt()).isEqualTo(posted.createdAt());
        assertThat(event.transaction().postings())
                .extracting(TransferPostedEvent.Posting::accountId)
                .containsExactlyInAnyOrder(cash.id(), alice.id());
    }

    @Test
    void queuedEventsStartUnpublished() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);

        PostedTransaction posted = transfer(cash.id(), alice.id(), 100);

        assertThat(jdbc.sql("""
                        SELECT count(*) FROM outbox
                        WHERE payload->'transaction'->>'id' = :id AND published_at IS NULL
                        """)
                .param("id", posted.id().toString())
                .query(Long.class)
                .single()).isEqualTo(2);
    }

    @Test
    void aRejectedTransferQueuesNothing() {
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        Account bob = open("Bob wallet", AccountType.LIABILITY);
        long before = queuedEvents();

        assertThatThrownBy(() -> transfer(alice.id(), bob.id(), 1))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(queuedEvents()).as("the rollback took the events with it").isEqualTo(before);
    }

    private long queuedEvents() {
        return jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();
    }

    private List<TransferPostedEvent> eventsFor(UUID transactionId) {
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

    private static TransferPostedEvent eventFor(List<TransferPostedEvent> events, UUID accountId) {
        return events.stream().filter(event -> event.accountId().equals(accountId)).findFirst().orElseThrow();
    }
}
