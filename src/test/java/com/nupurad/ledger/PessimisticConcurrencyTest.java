package com.nupurad.ledger;

import org.springframework.test.context.TestPropertySource;

import com.nupurad.ledger.ledger.ConcurrencyStrategy;

@TestPropertySource(properties = "ledger.concurrency.strategy=PESSIMISTIC")
class PessimisticConcurrencyTest extends ConcurrentTransfersTest {

    @Override
    protected ConcurrencyStrategy strategy() {
        return ConcurrencyStrategy.PESSIMISTIC;
    }
}
