package com.nupurad.ledger.account;

import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class AccountNotFoundException extends ApiException {

    public AccountNotFoundException(UUID accountId) {
        super(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Account " + accountId + " does not exist");
    }
}
