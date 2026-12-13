package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.ledger.ConcurrencyStrategy;

@TestPropertySource(properties = "ledger.concurrency.strategy=OPTIMISTIC")
class OptimisticConcurrencyTest extends ConcurrentTransfersTest {

    @Override
    protected ConcurrencyStrategy strategy() {
        return ConcurrencyStrategy.OPTIMISTIC;
    }

    /** Under heavy contention some transfers may exhaust their retries: that is a 503, never a wrong balance. */
    @Override
    protected boolean mayGiveUp() {
        return true;
    }

    @Test
    void contentionTriggersRetries() throws Exception {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account payer = open("Payer wallet", AccountType.LIABILITY);
        Account payee = open("Payee wallet", AccountType.LIABILITY);
        transfer(cash.id(), payer.id(), 100_000);
        double retriesBefore = meterRegistry.counter("ledger.optimistic.retries").count();

        Outcomes outcomes = fireAtOnce(100, i -> transfer(payer.id(), payee.id(), 10));

        outcomes.assertNoUnexpectedErrors(true);
        assertThat(meterRegistry.counter("ledger.optimistic.retries").count()).isGreaterThan(retriesBefore);
        assertThat(balance(payee.id())).isEqualTo(outcomes.posted.get() * 10L);
        assertThat(balance(payer.id())).isEqualTo(100_000 - outcomes.posted.get() * 10L);
    }
}
