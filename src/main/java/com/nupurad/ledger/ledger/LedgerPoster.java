package com.nupurad.ledger.ledger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.nupurad.ledger.account.AccountNotFoundException;
import com.nupurad.ledger.account.AccountRef;
import com.nupurad.ledger.account.AccountRepository;
import com.nupurad.ledger.common.ApiException;
import com.nupurad.ledger.common.ConcurrencyConflictException;
import com.nupurad.ledger.outbox.OutboxWriter;

/**
 * The only way money moves. Posts a balanced transaction: writes the journal
 * header and its immutable entries, then applies the balance changes with the
 * configured {@link BalanceUpdater}, all in one database transaction.
 */
@Service
public class LedgerPoster {

    /**
     * Lock order for balance updates. Comparing UUIDs as strings matches
     * Postgres's ordering of the uuid type (Java's UUID.compareTo uses signed
     * longs and can disagree), so every strategy locks rows in the same order.
     */
    private static final Comparator<UUID> LOCK_ORDER = Comparator.comparing(UUID::toString);

    private final AccountRepository accounts;
    private final LedgerRepository ledger;
    private final BalanceUpdater balanceUpdater;
    private final OutboxWriter outbox;
    private final LedgerMetrics metrics;
    private final TransactionTemplate attempt;
    private final int maxAttempts;
    private final long baseBackoffNanos;

    public LedgerPoster(AccountRepository accounts, LedgerRepository ledger, BalanceUpdater balanceUpdater,
            OutboxWriter outbox, LedgerMetrics metrics, ConcurrencyProperties properties,
            PlatformTransactionManager transactionManager) {
        this.accounts = accounts;
        this.ledger = ledger;
        this.balanceUpdater = balanceUpdater;
        this.outbox = outbox;
        this.metrics = metrics;
        this.attempt = new TransactionTemplate(transactionManager);
        this.attempt.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.maxAttempts = properties.optimisticMaxAttempts();
        this.baseBackoffNanos = properties.optimisticBaseBackoff().toNanos();
    }

    @Transactional
    public PostedTransaction post(PostingRequest request) {
        return metrics.postingTimer().record(() -> {
            try {
                PostedTransaction posted = postWithRetries(request);
                metrics.outcome("posted");
                return posted;
            }
            catch (ApiException ex) {
                metrics.outcome(ex.code());
                throw ex;
            }
            catch (ConcurrencyConflictException ex) {
                metrics.outcome("concurrency_conflict");
                throw ex;
            }
        });
    }

    private PostedTransaction postWithRetries(PostingRequest request) {
        long amount = requireBalanced(request.legs());
        if (!balanceUpdater.retriesOnConflict()) {
            return postOnce(request, amount);
        }
        // Each attempt runs in its own savepoint: a lost version race rolls back
        // only that attempt's header, entries and balance writes, then we retry.
        for (int attemptNumber = 1;; attemptNumber++) {
            try {
                return attempt.execute(status -> postOnce(request, amount));
            }
            catch (OptimisticLockConflictException conflict) {
                metrics.optimisticRetry();
                if (attemptNumber >= maxAttempts) {
                    throw new ConcurrencyConflictException(attemptNumber);
                }
                backOff(attemptNumber);
            }
        }
    }

    private PostedTransaction postOnce(PostingRequest request, long amount) {
        Map<UUID, AccountRef> involved = accounts.findRefsById(
                        request.legs().stream().map(Leg::accountId).distinct().toList())
                .stream()
                .collect(Collectors.toMap(AccountRef::id, Function.identity()));
        for (Leg leg : request.legs()) {
            AccountRef account = involved.get(leg.accountId());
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

        // Balance updates come last, so row locks are held only until COMMIT,
        // and in LOCK_ORDER, so two opposite transfers can never deadlock.
        Map<UUID, Long> netChanges = new TreeMap<>(LOCK_ORDER);
        for (Leg leg : request.legs()) {
            long change = involved.get(leg.accountId()).type().balanceChange(leg.direction(), leg.amount());
            netChanges.merge(leg.accountId(), change, Math::addExact);
        }
        List<BalanceChange> changes = new ArrayList<>();
        netChanges.forEach((accountId, change) -> {
            if (change != 0) {
                AccountRef account = involved.get(accountId);
                changes.add(new BalanceChange(accountId, change, account.allowNegative(), account.shardCount()));
            }
        });
        // Unchecked exceptions from here roll back the header and entries too.
        balanceUpdater.apply(changes);

        PostedTransaction posted = new PostedTransaction(transactionId, request.type(), TransactionStatus.POSTED,
                request.currency(), amount, request.description(), createdAt, entries);
        // Same transaction as the entries: the ledger and the announcement commit together.
        outbox.recordTransferPosted(posted);
        return posted;
    }

    /** Exponential backoff with full jitter: sleep a random time up to base * 2^(attempt - 1). */
    private void backOff(int attemptNumber) {
        long cap = baseBackoffNanos << Math.min(attemptNumber - 1, 10);
        long nanos = ThreadLocalRandom.current().nextLong(cap + 1);
        try {
            Thread.sleep(nanos / 1_000_000, (int) (nanos % 1_000_000));
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ConcurrencyConflictException(attemptNumber);
        }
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
