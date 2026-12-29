package com.nupurad.ledger.transfer;

import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class SameAccountTransferException extends ApiException {

    public SameAccountTransferException(UUID accountId) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "SAME_ACCOUNT",
                "Cannot transfer from account " + accountId + " to itself");
    }
}
