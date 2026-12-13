package com.nupurad.ledger.idempotency;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class InvalidIdempotencyKeyException extends ApiException {

    public InvalidIdempotencyKeyException() {
        super(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                "Idempotency-Key must be 1 to 255 visible ASCII characters with no spaces");
    }
}
