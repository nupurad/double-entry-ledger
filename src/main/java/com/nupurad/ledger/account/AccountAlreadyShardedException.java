package com.nupurad.ledger.account;

import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.nupurad.ledger.common.ApiException;

public class AccountAlreadyShardedException extends ApiException {

    public AccountAlreadyShardedException(UUID accountId, int shardCount) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_ALREADY_SHARDED",
                "Account " + accountId + " is already split across " + shardCount + " shards");
    }
}
