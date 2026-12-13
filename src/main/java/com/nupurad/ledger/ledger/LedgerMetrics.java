package com.nupurad.ledger.ledger;

import java.util.Locale;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Ledger metrics, exported at /actuator/prometheus. Every metric also carries
 * a {@code strategy} tag (set in application.yml), so runs with different
 * strategies can be compared side by side in Grafana.
 */
@Component
public class LedgerMetrics {

    private final MeterRegistry registry;
    private final Timer postingTimer;
    private final Counter optimisticRetries;

    public LedgerMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.postingTimer = Timer.builder("ledger.posting")
                .description("Time to post one transaction, including optimistic retries")
                .publishPercentileHistogram()
                .register(registry);
        this.optimisticRetries = Counter.builder("ledger.optimistic.retries")
                .description("Optimistic attempts that lost a version race and were retried")
                .register(registry);
    }

    public Timer postingTimer() {
        return postingTimer;
    }

    public void optimisticRetry() {
        optimisticRetries.increment();
    }

    /** Counts a posting outcome: "posted" or an error code such as "insufficient_funds". */
    public void outcome(String outcome) {
        registry.counter("ledger.postings", "outcome", outcome.toLowerCase(Locale.ROOT)).increment();
    }
}
