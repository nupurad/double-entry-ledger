package com.nupurad.ledger.outbox;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Moves queued events from the outbox table to Kafka.
 *
 * <p>Each pass is one database transaction: claim a batch with
 * {@code FOR UPDATE SKIP LOCKED}, publish it, wait for the broker to
 * acknowledge every message, then mark the rows published and commit. A
 * failure anywhere rolls the batch back, so the rows stay unpublished and the
 * next pass retries them.
 *
 * <p>That makes delivery <em>at least once</em>, never at most once. If the
 * broker acknowledges a message and the commit then fails, the event is
 * published again next pass. Consumers are expected to deduplicate, which is
 * what {@code processed_events} is for.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxProperties properties;
    private final TransactionTemplate transaction;
    private final Counter published;
    private final Counter failures;
    private final AtomicLong pending = new AtomicLong();

    public OutboxRelay(OutboxRepository repository, KafkaTemplate<String, String> kafka,
            OutboxProperties properties, PlatformTransactionManager transactionManager, MeterRegistry registry) {
        this.repository = repository;
        this.kafka = kafka;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.published = Counter.builder("ledger.outbox.published")
                .description("Events successfully published to Kafka")
                .register(registry);
        this.failures = Counter.builder("ledger.outbox.failures")
                .description("Relay passes that failed and will be retried")
                .register(registry);
        Gauge.builder("ledger.outbox.pending", pending, AtomicLong::doubleValue)
                .description("Events written but not yet published: how far the relay is behind")
                .register(registry);
    }

    @Scheduled(fixedDelayString = "${ledger.outbox.poll-interval-ms:200}")
    public void poll() {
        if (!properties.relayEnabled()) {
            return;
        }
        try {
            // Keep going while batches come back full: a burst drains without
            // waiting a poll interval per batch.
            while (publishBatch() == properties.batchSize()) {
                continue;
            }
        }
        catch (RuntimeException ex) {
            failures.increment();
            log.warn("Outbox relay pass failed, retrying on the next poll: {}", ex.toString());
        }
    }

    /** Publishes one batch in a single transaction. Returns how many events it sent. */
    public int publishBatch() {
        Integer sent = transaction.execute(status -> {
            List<OutboxRecord> batch = repository.claimBatch(properties.batchSize());
            if (batch.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<SendResult<String, String>>> acks = batch.stream()
                    // Keyed by account, so every event for one account goes to one
                    // partition and arrives in the order it was written.
                    .map(record -> kafka.send(properties.topic(), record.aggregateId().toString(), record.payload()))
                    .toList();
            // Wait for every broker acknowledgement before marking anything published.
            CompletableFuture.allOf(acks.toArray(CompletableFuture[]::new)).join();

            repository.markPublished(batch.stream().map(OutboxRecord::id).toList());
            published.increment(batch.size());
            return batch.size();
        });
        pending.set(repository.countUnpublished());
        return sent == null ? 0 : sent;
    }

    /** Events written but not yet published, as of the last pass. */
    public long pendingEvents() {
        return pending.get();
    }
}
