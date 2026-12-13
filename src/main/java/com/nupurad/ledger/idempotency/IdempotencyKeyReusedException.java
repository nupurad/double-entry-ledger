package com.nupurad.ledger.idempotency;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class IdempotencyKeyReusedException extends ApiException {

    public IdempotencyKeyReusedException() {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED",
                "This Idempotency-Key was already used with a different request body");
    }
}
