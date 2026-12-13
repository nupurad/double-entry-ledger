package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.RepeatedTest;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.ledger.InsufficientFundsException;

class ConcurrentTransfersTest extends IntegrationTest {

    private static final int TRANSFERS = 200;
    private static final long AMOUNT = 10;

    /**
     * Fires 200 transfers at once, half in each direction between the same two
     * accounts: the worst case for lost updates and deadlocks. Money must be
     * neither created nor destroyed, and stored balances must match the entries.
     */
    @RepeatedTest(3)
    void concurrentTransfersNeverCreateOrDestroyMoney() throws Exception {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account a = open("Wallet A", AccountType.LIABILITY);
        Account b = open("Wallet B", AccountType.LIABILITY);
        transfer(cash.id(), a.id(), 1_000);
        transfer(cash.id(), b.id(), 1_000);

        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger posted = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < TRANSFERS; i++) {
                boolean aToB = i % 2 == 0;
                executor.submit(() -> {
                    start.await();
                    try {
                        transfer(aToB ? a.id() : b.id(), aToB ? b.id() : a.id(), AMOUNT);
                        posted.incrementAndGet();
                    } catch (InsufficientFundsException e) {
                        rejected.incrementAndGet();
                    } catch (Throwable t) {
                        unexpected.add(t);
                    }
                    return null;
                });
            }
            start.countDown(); // release all transfers at the same moment
        } // close() waits for every task to finish

        assertThat(unexpected).as("deadlocks or other errors").isEmpty();
        assertThat(posted.get() + rejected.get()).isEqualTo(TRANSFERS);
        assertThat(balance(a.id()) + balance(b.id())).isEqualTo(2_000);
        assertThat(balance(a.id())).isNotNegative().isEqualTo(balanceFromEntries(a.id()));
        assertThat(balance(b.id())).isNotNegative().isEqualTo(balanceFromEntries(b.id()));
        assertThat(balance(cash.id())).isEqualTo(2_000).isEqualTo(balanceFromEntries(cash.id()));
    }
}
