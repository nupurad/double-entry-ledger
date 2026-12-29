package com.nupurad.ledger.ledger;

import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class CurrencyMismatchException extends ApiException {

    public CurrencyMismatchException(UUID accountId, String accountCurrency, String requestedCurrency) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "CURRENCY_MISMATCH",
                "Account " + accountId + " holds " + accountCurrency + ", not " + requestedCurrency);
    }
}
