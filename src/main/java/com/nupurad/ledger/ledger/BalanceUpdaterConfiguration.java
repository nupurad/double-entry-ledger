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
    ShardBalanceWriter shardBalanceWriter(JdbcClient jdbc) {
        return new ShardBalanceWriter(jdbc);
    }

    @Bean
    BalanceUpdater balanceUpdater(ConcurrencyProperties properties, JdbcClient jdbc, ShardBalanceWriter shards) {
        log.info("Ledger concurrency strategy: {}", properties.strategy());
        BalanceUpdater strategy = switch (properties.strategy()) {
            case ATOMIC -> new AtomicBalanceUpdater(jdbc);
            case PESSIMISTIC -> new PessimisticBalanceUpdater(jdbc);
            case OPTIMISTIC -> new OptimisticBalanceUpdater(jdbc);
        };
        // Sharded accounts have their own write path; everything else uses the strategy above.
        return new ShardAwareBalanceUpdater(strategy, shards);
    }
}
