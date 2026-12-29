package com.nupurad.ledger.ledger;

import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class InsufficientFundsException extends ApiException {

    public InsufficientFundsException(UUID accountId) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS",
                "Account " + accountId + " has insufficient funds");
    }
}
