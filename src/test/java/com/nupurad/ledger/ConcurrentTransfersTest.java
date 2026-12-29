package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.common.ConcurrencyConflictException;
import com.nupurad.ledger.ledger.BalanceUpdater;
import com.nupurad.ledger.ledger.ConcurrencyStrategy;
import com.nupurad.ledger.ledger.InsufficientFundsException;
import com.nupurad.ledger.ledger.ShardAwareBalanceUpdater;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * The correctness contract every concurrency strategy must meet. Each
 * subclass runs these same tests with a different
 * {@code ledger.concurrency.strategy}.
 */
abstract class ConcurrentTransfersTest extends IntegrationTest {

    private static final int TRANSFERS = 200;
    private static final long AMOUNT = 10;

    @Autowired
    private BalanceUpdater balanceUpdater;

    @Autowired
    protected MeterRegistry meterRegistry;

    /** The strategy this subclass is meant to run, checked so a mis-wired test can't pass silently. */
    protected abstract ConcurrencyStrategy strategy();

    /** True if the strategy may give up under contention (503) instead of always posting or rejecting. */
    protected boolean mayGiveUp() {
        return false;
    }

    @Test
    void runsTheConfiguredStrategy() {
        // Every account goes through the shard-aware wrapper; the strategy sits underneath it.
        assertThat(balanceUpdater).isInstanceOf(ShardAwareBalanceUpdater.class);
        assertThat(((ShardAwareBalanceUpdater) balanceUpdater).delegate().getClass().getSimpleName())
                .startsWithIgnoringCase(strategy().name());
    }

    /**
     * 200 transfers at once, half in each direction between the same two
     * accounts: the worst case for lost updates and deadlocks. Money must be
     * neither created nor destroyed, and stored balances must match the entries.
     */
    @RepeatedTest(3)
    void oppositeTransfersNeverCreateOrDestroyMoneyOrDeadlock() throws Exception {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account a = open("Wallet A", AccountType.LIABILITY);
        Account b = open("Wallet B", AccountType.LIABILITY);
        transfer(cash.id(), a.id(), 1_000);
        transfer(cash.id(), b.id(), 1_000);

        Outcomes outcomes = fireAtOnce(TRANSFERS, i -> {
            boolean aToB = i % 2 == 0;
            transfer(aToB ? a.id() : b.id(), aToB ? b.id() : a.id(), AMOUNT);
        });

        outcomes.assertNoUnexpectedErrors(mayGiveUp());
        assertThat(balance(a.id()) + balance(b.id())).isEqualTo(2_000);
        assertThat(balance(a.id())).isNotNegative().isEqualTo(balanceFromEntries(a.id()));
        assertThat(balance(b.id())).isNotNegative().isEqualTo(balanceFromEntries(b.id()));
        assertThat(balance(cash.id())).isEqualTo(2_000).isEqualTo(balanceFromEntries(cash.id()));
    }

    /**
     * 150 concurrent debits of 10 from an account holding 1,000: at most 100
     * can succeed. A strategy with a lost-update bug would let more through.
     */
    @Test
    void concurrentDebitsNeverOverdraw() throws Exception {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account payer = open("Payer wallet", AccountType.LIABILITY);
        Account payee = open("Payee wallet", AccountType.LIABILITY);
        transfer(cash.id(), payer.id(), 1_000);

        Outcomes outcomes = fireAtOnce(150, i -> transfer(payer.id(), payee.id(), AMOUNT));

        outcomes.assertNoUnexpectedErrors(mayGiveUp());
        assertThat(balance(payer.id())).isNotNegative();
        assertThat(balance(payer.id()) + balance(payee.id())).isEqualTo(1_000);
        assertThat(balance(payee.id())).isEqualTo(outcomes.posted.get() * AMOUNT);
        assertThat(balance(payer.id())).isEqualTo(balanceFromEntries(payer.id()));
        assertThat(balance(payee.id())).isEqualTo(balanceFromEntries(payee.id()));
        if (!mayGiveUp()) {
            // Without give-ups, exactly the affordable 100 succeed and the other 50 are rejected.
            assertThat(outcomes.posted.get()).isEqualTo(100);
            assertThat(outcomes.rejected.get()).isEqualTo(50);
        }
    }

    // --- helpers -----------------------------------------------------------

    @FunctionalInterface
    protected interface TransferAction {
        void run(int index) throws Exception;
    }

    protected static final class Outcomes {
        final AtomicInteger posted = new AtomicInteger();
        final AtomicInteger rejected = new AtomicInteger();
        final AtomicInteger gaveUp = new AtomicInteger();
        final Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

        void assertNoUnexpectedErrors(boolean mayGiveUp) {
            assertThat(unexpected).as("deadlocks or other errors").isEmpty();
            if (!mayGiveUp) {
                assertThat(gaveUp.get()).as("concurrency conflicts").isZero();
            }
        }
    }

    protected Outcomes fireAtOnce(int count, TransferAction action) throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        Outcomes outcomes = new Outcomes();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < count; i++) {
                int index = i;
                executor.submit(() -> {
                    start.await();
                    try {
                        action.run(index);
                        outcomes.posted.incrementAndGet();
                    } catch (InsufficientFundsException e) {
                        outcomes.rejected.incrementAndGet();
                    } catch (ConcurrencyConflictException e) {
                        outcomes.gaveUp.incrementAndGet();
                    } catch (Throwable t) {
                        outcomes.unexpected.add(t);
                    }
                    return null;
                });
            }
            start.countDown(); // release everything at the same moment
        } // close() waits for every task to finish
        return outcomes;
    }
}
