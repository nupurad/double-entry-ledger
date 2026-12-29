package com.nupurad.ledger.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Picks the balance-update strategy once, at startup, from {@code ledger.concurrency.strategy}. */
@Configuration(proxyBeanMethods = false)
public class BalanceUpdaterConfiguration {

    private static final Logger log = LoggerFactory.getLogger(BalanceUpdaterConfiguration.class);

    @Bean
    BalanceUpdater balanceUpdater(ConcurrencyProperties properties, JdbcClient jdbc) {
        log.info("Ledger concurrency strategy: {}", properties.strategy());
        return switch (properties.strategy()) {
            case ATOMIC -> new AtomicBalanceUpdater(jdbc);
            case PESSIMISTIC -> new PessimisticBalanceUpdater(jdbc);
            case OPTIMISTIC -> new OptimisticBalanceUpdater(jdbc);
        };
    }
}
