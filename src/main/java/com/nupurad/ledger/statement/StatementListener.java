package com.nupurad.ledger.statement;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.nupurad.ledger.outbox.TransferPostedEvent;

import tools.jackson.databind.json.JsonMapper;

/** Reads ledger events off Kafka and hands them to the projection. */
@Component
public class StatementListener {

    private static final Logger log = LoggerFactory.getLogger(StatementListener.class);

    private final StatementProjector projector;
    private final JsonMapper json;

    public StatementListener(StatementProjector projector, JsonMapper json) {
        this.projector = projector;
        this.json = json;
    }

    @KafkaListener(topics = "${ledger.outbox.topic:ledger.transfers}",
            groupId = "${ledger.statement.consumer-group:ledger-statement}")
    public void onTransferPosted(String payload) {
        TransferPostedEvent event = json.readValue(payload, TransferPostedEvent.class);
        boolean applied = projector.apply(event);
        if (!applied && log.isDebugEnabled()) {
            log.debug("Event {} was already applied; ignoring the duplicate", event.eventId());
        }
    }
}
