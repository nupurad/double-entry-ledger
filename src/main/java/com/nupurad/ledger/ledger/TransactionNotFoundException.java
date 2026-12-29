package com.nupurad.ledger.ledger;

import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class TransactionNotFoundException extends ApiException {

    public TransactionNotFoundException(UUID id) {
        super(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND", "Transaction " + id + " does not exist");
    }
}
