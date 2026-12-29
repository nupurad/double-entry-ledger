package com.nupurad.ledger.ledger;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.nupurad.ledger.account.Account;
import com.nupurad.ledger.account.AccountNotFoundException;
import com.nupurad.ledger.account.AccountRepository;

/**
 * The only way money moves. Posts a balanced transaction: writes the journal
 * header and its immutable entries, then updates the stored balances, all in
 * one database transaction.
 */
@Service
public class LedgerPoster {

    private final AccountRepository accounts;
    private final LedgerRepository ledger;

    public LedgerPoster(AccountRepository accounts, LedgerRepository ledger) {
        this.accounts = accounts;
        this.ledger = ledger;
    }

    @Transactional
    public PostedTransaction post(PostingRequest request) {
        long amount = requireBalanced(request.legs());

        Map<UUID, Account> involved = accounts.findAllById(
                        request.legs().stream().map(Leg::accountId).distinct().toList())
                .stream()
                .collect(Collectors.toMap(Account::id, Function.identity()));
        for (Leg leg : request.legs()) {
            Account account = involved.get(leg.accountId());
            if (account == null) {
                throw new AccountNotFoundException(leg.accountId());
            }
            if (!account.currency().equals(request.currency())) {
                throw new CurrencyMismatchException(account.id(), account.currency(), request.currency());
            }
        }

        UUID transactionId = UUID.randomUUID();
        Instant createdAt = ledger.insertTransaction(transactionId, request.type(), TransactionStatus.POSTED,
                request.currency(), amount, request.description());
        List<Entry> entries = request.legs().stream()
                .map(leg -> new Entry(UUID.randomUUID(), leg.accountId(), leg.direction(), leg.amount(),
                        request.currency()))
                .toList();
        ledger.insertEntries(transactionId, entries);

        // Balance updates come last, so row locks are held only until COMMIT.
        // A TreeMap orders them by account id: every transfer locks accounts in
        // the same order, so two opposite transfers can never deadlock.
        Map<UUID, Long> balanceChanges = new TreeMap<>();
        for (Leg leg : request.legs()) {
            long change = involved.get(leg.accountId()).type().balanceChange(leg.direction(), leg.amount());
            balanceChanges.merge(leg.accountId(), change, Math::addExact);
        }
        balanceChanges.forEach((accountId, change) -> {
            if (change == 0) {
                return;
            }
            boolean guard = change < 0 && !involved.get(accountId).allowNegative();
            if (!accounts.applyBalanceChange(accountId, change, guard)) {
                // Unchecked exception: Spring rolls back the header and entries too.
                throw new InsufficientFundsException(accountId);
            }
        });

        return new PostedTransaction(transactionId, request.type(), TransactionStatus.POSTED,
                request.currency(), amount, request.description(), createdAt, entries);
    }

    /** Checks the double-entry rule and returns the transaction amount (total debits). */
    private static long requireBalanced(List<Leg> legs) {
        if (legs == null || legs.size() < 2) {
            throw new UnbalancedTransactionException("A transaction needs at least two legs");
        }
        long debits = 0;
        long credits = 0;
        for (Leg leg : legs) {
            if (leg.amount() <= 0) {
                throw new UnbalancedTransactionException("Every leg must have a positive amount");
            }
            if (leg.direction() == Direction.DEBIT) {
                debits = Math.addExact(debits, leg.amount());
            } else {
                credits = Math.addExact(credits, leg.amount());
            }
        }
        if (debits == 0 || debits != credits) {
            throw new UnbalancedTransactionException(
                    "Debits (" + debits + ") must equal credits (" + credits + ")");
        }
        return debits;
    }
}
