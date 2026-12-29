package com.nupurad.ledger.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code ledger.outbox}.
 *
 * @param topic         Kafka topic the relay publishes to
 * @param partitions    partitions to create the topic with; events are keyed by
 *                      account, so ordering holds per account however many there are
 * @param batchSize     rows the relay takes per poll
 * @param pollIntervalMs delay between polls once the previous one has finished
 * @param relayEnabled  turn the relay off where nothing should publish, such as tests
 */
@ConfigurationProperties("ledger.outbox")
public record OutboxProperties(
        String topic,
        Integer partitions,
        Integer batchSize,
        Long pollIntervalMs,
        Boolean relayEnabled) {

    public OutboxProperties {
        if (topic == null || topic.isBlank()) {
            topic = "ledger.transfers";
        }
        if (partitions == null || partitions < 1) {
            partitions = 6;
        }
        if (batchSize == null || batchSize < 1) {
            batchSize = 200;
        }
        if (pollIntervalMs == null || pollIntervalMs < 1) {
            pollIntervalMs = 200L;
        }
        if (relayEnabled == null) {
            relayEnabled = true;
        }
    }
}
