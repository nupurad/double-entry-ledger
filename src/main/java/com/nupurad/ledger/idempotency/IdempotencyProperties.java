package com.nupurad.ledger.idempotency;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under {@code ledger.idempotency}. */
@ConfigurationProperties("ledger.idempotency")
public record IdempotencyProperties(Duration cacheTtl) {

    public IdempotencyProperties {
        if (cacheTtl == null) {
            cacheTtl = Duration.ofHours(24);
        }
    }
}
