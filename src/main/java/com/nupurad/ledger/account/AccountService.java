package com.nupurad.ledger.account;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    private final AccountRepository accounts;

    public AccountService(AccountRepository accounts) {
        this.accounts = accounts;
    }

    /** Opens an account with a zero balance. Money only arrives through ledger transactions. */
    @Transactional
    public Account open(OpenAccountRequest request) {
        UUID id = accounts.insert(
                UUID.randomUUID(),
                request.name(),
                request.type(),
                request.currency(),
                Boolean.TRUE.equals(request.allowNegative()),
                request.shardCountOrDefault());
        return get(id);
    }

    /**
     * Splits a busy account's balance across several rows, so concurrent credits
     * stop queueing on one row lock.
     */
    @Transactional
    public Account shard(UUID id, ShardAccountRequest request) {
        return accounts.shard(id, request.shardCount());
    }

    public Account get(UUID id) {
        return accounts.findById(id).orElseThrow(() -> new AccountNotFoundException(id));
    }
}
