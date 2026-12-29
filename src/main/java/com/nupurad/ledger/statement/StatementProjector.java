package com.nupurad.ledger.statement;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.nupurad.ledger.outbox.TransferPostedEvent;

/**
 * Builds the statement read model from ledger events.
 *
 * <p>Kafka delivers at least once, so the same event can arrive twice. Claiming
 * the event id and writing the statement line happen in one transaction: either
 * both land or neither does, which turns at-least-once delivery into
 * exactly-once effects. A second copy of the event finds the id already claimed
 * and does nothing.
 *
 * <p>Separate from the Kafka listener on purpose, so this logic can be tested
 * without a broker.
 */
@Service
public class StatementProjector {

    public static final String CONSUMER = "statement";

    private final StatementRepository statements;

    public StatementProjector(StatementRepository statements) {
        this.statements = statements;
    }

    /** @return true if the event was applied, false if it had already been handled */
    @Transactional
    public boolean apply(TransferPostedEvent event) {
        if (!statements.claimEvent(CONSUMER, event.eventId())) {
            return false;
        }
        statements.append(event);
        return true;
    }
}
