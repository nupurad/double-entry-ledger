package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountNotFoundException;
import com.nupurad.ledger.account.AccountType;
import com.nupurad.ledger.ledger.CurrencyMismatchException;
import com.nupurad.ledger.ledger.Direction;
import com.nupurad.ledger.ledger.Entry;
import com.nupurad.ledger.ledger.InsufficientFundsException;
import com.nupurad.ledger.ledger.PostedTransaction;
import com.nupurad.ledger.ledger.TransactionStatus;
import com.nupurad.ledger.transfer.SameAccountTransferException;

class LedgerPostingTest extends IntegrationTest {

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void topUpAndTransferMoveMoneyAndKeepTheBooksBalanced() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        Account bob = open("Bob wallet", AccountType.LIABILITY);

        // Top-up: debit cash (the platform holds more), credit Alice (it owes her more).
        transfer(cash.id(), alice.id(), 10_000);
        PostedTransaction payment = transfer(alice.id(), bob.id(), 2_500);

        assertThat(payment.status()).isEqualTo(TransactionStatus.POSTED);
        assertThat(payment.entries()).hasSize(2);
        long debits = payment.entries().stream()
                .filter(e -> e.direction() == Direction.DEBIT).mapToLong(Entry::amountMinor).sum();
        long credits = payment.entries().stream()
                .filter(e -> e.direction() == Direction.CREDIT).mapToLong(Entry::amountMinor).sum();
        assertThat(debits).isEqualTo(credits).isEqualTo(2_500);

        assertThat(balance(cash.id())).isEqualTo(10_000);
        assertThat(balance(alice.id())).isEqualTo(7_500);
        assertThat(balance(bob.id())).isEqualTo(2_500);
        for (Account account : new Account[] { cash, alice, bob }) {
            assertThat(balance(account.id())).isEqualTo(balanceFromEntries(account.id()));
        }

        assertThat(transferService.get(payment.id())).isEqualTo(payment);
    }

    @Test
    void overdraftIsRejectedAndNothingIsWritten() {
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        Account bob = open("Bob wallet", AccountType.LIABILITY);

        assertThatThrownBy(() -> transfer(alice.id(), bob.id(), 1))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(balance(alice.id())).isZero();
        assertThat(balance(bob.id())).isZero();
        assertThat(entryCount(alice.id())).isZero();
        assertThat(entryCount(bob.id())).isZero();
    }

    @Test
    void currencyMismatchIsRejected() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account euroWallet = open("Euro wallet", AccountType.LIABILITY, "EUR");

        assertThatThrownBy(() -> transfer(cash.id(), euroWallet.id(), 100))
                .isInstanceOf(CurrencyMismatchException.class);
    }

    @Test
    void transferToTheSameAccountIsRejected() {
        Account alice = open("Alice wallet", AccountType.LIABILITY);

        assertThatThrownBy(() -> transfer(alice.id(), alice.id(), 100))
                .isInstanceOf(SameAccountTransferException.class);
    }

    @Test
    void unknownAccountIsRejected() {
        Account cash = open("Platform cash", AccountType.ASSET);

        assertThatThrownBy(() -> transfer(cash.id(), UUID.randomUUID(), 100))
                .isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void entriesCannotBeChangedOrDeleted() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        transfer(cash.id(), alice.id(), 500);

        assertThatThrownBy(() -> jdbc.sql("UPDATE entries SET amount = 1 WHERE account_id = :id")
                .param("id", alice.id()).update())
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("immutable");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM entries WHERE account_id = :id")
                .param("id", alice.id()).update())
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("immutable");
    }

    @Test
    void databaseRejectsAnUnbalancedTransactionAtCommit() {
        Account cash = open("Platform cash", AccountType.ASSET);
        Account alice = open("Alice wallet", AccountType.LIABILITY);
        UUID transactionId = UUID.randomUUID();

        // Bypass the application and write 100 debit / 90 credit straight to the tables.
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.sql("""
                    INSERT INTO transactions (id, type, status, currency, amount)
                    VALUES (:id, 'TRANSFER', 'POSTED', 'USD', 100)
                    """).param("id", transactionId).update();
            jdbc.sql("""
                    INSERT INTO entries (id, transaction_id, account_id, direction, amount, currency)
                    VALUES (:e1, :tx, :cash, 'DEBIT', 100, 'USD'),
                           (:e2, :tx, :alice, 'CREDIT', 90, 'USD')
                    """)
                    .param("e1", UUID.randomUUID()).param("e2", UUID.randomUUID())
                    .param("tx", transactionId).param("cash", cash.id()).param("alice", alice.id())
                    .update();
        })).hasStackTraceContaining("unbalanced");

        assertThat(entryCount(cash.id())).isZero();
    }
}
