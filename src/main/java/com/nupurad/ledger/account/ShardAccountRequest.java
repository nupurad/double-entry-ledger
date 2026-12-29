package com.nupurad.ledger.account;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Splits an existing account's balance across {@code shardCount} rows. */
public record ShardAccountRequest(@NotNull @Min(2) @Max(64) Integer shardCount) {
}
