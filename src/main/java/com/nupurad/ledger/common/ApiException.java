package com.nupurad.ledger.common;

import org.springframework.http.HttpStatus;

/**
 * Base class for business errors. Each one carries the HTTP status and the
 * machine-readable code that {@link ApiErrors} puts in the response.
 */
public abstract class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    protected ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
