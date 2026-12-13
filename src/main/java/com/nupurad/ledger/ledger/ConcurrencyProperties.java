package com.nupurad.ledger.ledger;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under {@code ledger.concurrency}. */
@ConfigurationProperties("ledger.concurrency")
public record ConcurrencyProperties(
        ConcurrencyStrategy strategy,
        Integer optimisticMaxAttempts,
        Duration optimisticBaseBackoff) {

    public ConcurrencyProperties {
        if (strategy == null) {
            strategy = ConcurrencyStrategy.ATOMIC;
        }
        if (optimisticMaxAttempts == null || optimisticMaxAttempts < 1) {
            optimisticMaxAttempts = 5;
        }
        if (optimisticBaseBackoff == null) {
            optimisticBaseBackoff = Duration.ofMillis(2);
        }
    }
}
