package com.nupurad.ledger.account;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * @param shardCount how many rows to split this account's balance across.
 *                   1 (the default) is right for almost every account; raise it
 *                   for an account you expect to be written to constantly.
 */
public record OpenAccountRequest(
        @NotBlank @Size(max = 200) String name,
        @NotNull AccountType type,
        @NotNull @Pattern(regexp = "[A-Z]{3}", message = "must be a 3-letter ISO currency code") String currency,
        Boolean allowNegative,
        @Min(1) @Max(64) Integer shardCount) {

    public int shardCountOrDefault() {
        return shardCount == null ? 1 : shardCount;
    }
}
