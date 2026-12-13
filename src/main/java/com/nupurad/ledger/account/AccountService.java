package com.nupurad.ledger.account;

import java.util.UUID;

import org.springframework.stereotype.Service;

@Service
public class AccountService {

    private final AccountRepository accounts;

    public AccountService(AccountRepository accounts) {
        this.accounts = accounts;
    }

    /** Opens an account with a zero balance. Money only arrives through ledger transactions. */
    public Account open(OpenAccountRequest request) {
        return accounts.insert(
                UUID.randomUUID(),
                request.name(),
                request.type(),
                request.currency(),
                Boolean.TRUE.equals(request.allowNegative()));
    }

    public Account get(UUID id) {
        return accounts.findById(id).orElseThrow(() -> new AccountNotFoundException(id));
    }
}
