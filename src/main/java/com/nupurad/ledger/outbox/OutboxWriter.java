package com.nupurad.ledger.outbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.nupurad.ledger.ledger.Direction;
import com.nupurad.ledger.ledger.Entry;
import com.nupurad.ledger.ledger.PostedTransaction;

import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a posted transaction into the events other services will see, and
 * queues them in the outbox.
 *
 * <p>Called from inside the posting transaction on purpose: the events and the
 * entries commit together, so there is no window where money moved and nobody
 * was told, or where an event announced a transfer that later rolled back.
 */
@Component
public class OutboxWriter {

    private final OutboxRepository repository;
    private final JsonMapper json;

    public OutboxWriter(OutboxRepository repository, JsonMapper json) {
        this.repository = repository;
        this.json = json;
    }

    public void recordTransferPosted(PostedTransaction posted) {
        List<TransferPostedEvent.Posting> postings = posted.entries().stream()
                .map(entry -> new TransferPostedEvent.Posting(
                        entry.accountId(), entry.direction(), entry.amountMinor()))
                .toList();
        TransferPostedEvent.Transaction transaction = new TransferPostedEvent.Transaction(
                posted.id(), posted.type().name(), posted.status().name(), posted.currency(),
                posted.amountMinor(), posted.description(), posted.createdAt(), postings);

        // Net the postings per account: one event per account per transaction, which
        // is also what a statement line is. A transfer has one posting per account,
        // so this only matters if a future transaction type touches one account twice.
        Map<UUID, Long> netByAccount = new LinkedHashMap<>();
        for (Entry entry : posted.entries()) {
            long signed = entry.direction() == Direction.DEBIT ? entry.amountMinor() : -entry.amountMinor();
            netByAccount.merge(entry.accountId(), signed, Math::addExact);
        }

        List<OutboxRepository.PendingEvent> pending = new ArrayList<>(netByAccount.size());
        netByAccount.forEach((accountId, net) -> {
            if (net == 0) {
                return; // the transaction left this account where it was: nothing to announce
            }
            TransferPostedEvent event = new TransferPostedEvent(
                    UUID.randomUUID(),
                    posted.createdAt(),
                    accountId,
                    net > 0 ? Direction.DEBIT : Direction.CREDIT,
                    Math.abs(net),
                    posted.currency(),
                    counterparty(netByAccount.keySet(), accountId),
                    transaction);
            pending.add(new OutboxRepository.PendingEvent(
                    event.eventId(), TransferPostedEvent.TYPE, accountId, json.writeValueAsString(event)));
        });
        if (!pending.isEmpty()) {
            repository.insert(pending);
        }
    }

    /** The other side, when there is exactly one. Null for anything more complicated. */
    private static UUID counterparty(java.util.Set<UUID> accounts, UUID accountId) {
        if (accounts.size() != 2) {
            return null;
        }
        return accounts.stream().filter(other -> !other.equals(accountId)).findFirst().orElse(null);
    }
}
