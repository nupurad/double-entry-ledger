package com.nupurad.ledger.ledger;

import java.util.UUID;

/** Internal signal: an account's version changed between read and write. The poster retries. */
public class OptimisticLockConflictException extends RuntimeException {

    public OptimisticLockConflictException(UUID accountId) {
        super("Account " + accountId + " was changed by another transaction", null, false, false);
    }
}
