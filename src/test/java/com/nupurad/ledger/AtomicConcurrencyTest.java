package com.nupurad.ledger;

import com.nupurad.ledger.ledger.ConcurrencyStrategy;

/** ATOMIC is the default strategy, so this shares the default test context. */
class AtomicConcurrencyTest extends ConcurrentTransfersTest {

    @Override
    protected ConcurrencyStrategy strategy() {
        return ConcurrencyStrategy.ATOMIC;
    }
}
