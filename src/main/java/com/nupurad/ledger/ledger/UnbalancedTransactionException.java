package com.nupurad.ledger.ledger;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class UnbalancedTransactionException extends ApiException {

    public UnbalancedTransactionException(String reason) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "UNBALANCED_TRANSACTION", reason);
    }
}
