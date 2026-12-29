package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountAlreadyShardedException;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.account.ShardAccountRequest;
import com.nupurad.ledger.ledger.InsufficientFundsException;

/** A hot account's balance is split across rows, and still behaves like one balance. */
class ShardedAccountTest extends IntegrationTest {

    @Test
    void creditsSpreadAcrossShardsAndStillSumToTheBalance() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account merchant = openSharded("Hot merchant", AccountType.LIABILITY, 4);

        for (int i = 0; i < 20; i++) {
            transfer(cash.id(), merchant.id(), 10);
        }

        assertThat(balance(merchant.id())).isEqualTo(200);
        assertThat(balanceFromEntries(merchant.id())).isEqualTo(200);
        assertThat(shardBalances(merchant.id())).hasSize(4);
        assertThat(shardBalances(merchant.id()).stream().filter(b -> b > 0).count())
                .as("20 random credits should land on more than one shard")
                .isGreaterThan(1);
    }

    @Test
    void debitDrainsSeveralShardsWhenNoSingleShardHasEnough() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account merchant = openSharded("Hot merchant", AccountType.LIABILITY, 4);
        Account payout = open("Payout account", AccountType.LIABILITY);
        for (int i = 0; i < 20; i++) {
            transfer(cash.id(), merchant.id(), 10);
        }
        assertThat(shardBalances(merchant.id()).stream().max(Long::compare).orElseThrow())
                .as("no single shard should hold the whole 200")
                .isLessThan(200);

        // Takes the whole balance, so it has to drain every shard that holds anything.
        transfer(merchant.id(), payout.id(), 200);

        assertThat(balance(merchant.id())).isZero();
        assertThat(balance(payout.id())).isEqualTo(200);
        assertThat(shardBalances(merchant.id())).allSatisfy(b -> assertThat(b).isZero());
        assertThat(balanceFromEntries(merchant.id())).isZero();
    }

    @Test
    void shardedAccountCannotBeOverdrawn() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account merchant = openSharded("Hot merchant", AccountType.LIABILITY, 4);
        Account payout = open("Payout account", AccountType.LIABILITY);
        transfer(cash.id(), merchant.id(), 100);

        assertThatThrownBy(() -> transfer(merchant.id(), payout.id(), 101))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(balance(merchant.id())).isEqualTo(100);
        assertThat(balance(payout.id())).isZero();
        assertThat(balanceFromEntries(merchant.id())).isEqualTo(100);
    }

    @Test
    void promotingAnAccountMovesItsBalanceIntoShards() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account merchant = open("Merchant that got busy", AccountType.LIABILITY);
        transfer(cash.id(), merchant.id(), 500);
        assertThat(shardBalances(merchant.id())).isEmpty();

        Account sharded = accountService.shard(merchant.id(), new ShardAccountRequest(8));

        assertThat(sharded.shardCount()).isEqualTo(8);
        assertThat(balance(merchant.id())).isEqualTo(500);
        assertThat(shardBalances(merchant.id())).hasSize(8);
        assertThat(shardBalances(merchant.id()).stream().mapToLong(Long::longValue).sum()).isEqualTo(500);
        assertThat(storedAccountBalance(merchant.id())).as("money now lives in the shards").isZero();

        // It keeps working as one balance afterwards.
        transfer(cash.id(), merchant.id(), 100);
        assertThat(balance(merchant.id())).isEqualTo(600).isEqualTo(balanceFromEntries(merchant.id()));
    }

    @Test
    void anAccountCannotBeShardedTwice() {
        Account merchant = openSharded("Already sharded", AccountType.LIABILITY, 4);

        assertThatThrownBy(() -> accountService.shard(merchant.id(), new ShardAccountRequest(8)))
                .isInstanceOf(AccountAlreadyShardedException.class);
    }

    @Test
    void concurrentCreditsToOneHotAccountStayCorrect() throws Exception {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account merchant = openSharded("Hot merchant", AccountType.LIABILITY, 16);
        int payments = 200;

        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < payments; i++) {
                executor.submit(() -> {
                    start.await();
                    transfer(cash.id(), merchant.id(), 25);
                    return null;
                });
            }
            start.countDown();
        }

        assertThat(balance(merchant.id())).isEqualTo(payments * 25L);
        assertThat(balanceFromEntries(merchant.id())).isEqualTo(payments * 25L);
        assertThat(shardBalances(merchant.id()).stream().mapToLong(Long::longValue).sum())
                .isEqualTo(payments * 25L);
    }

    private List<Long> shardBalances(UUID accountId) {
        return jdbc.sql("SELECT balance FROM account_shards WHERE account_id = :id ORDER BY shard_no")
                .param("id", accountId)
                .query(Long.class)
                .list();
    }

    /** The account's own balance column, which a sharded account must keep at zero. */
    private long storedAccountBalance(UUID accountId) {
        return jdbc.sql("SELECT balance FROM accounts WHERE id = :id")
                .param("id", accountId)
                .query(Long.class)
                .single();
    }
}
