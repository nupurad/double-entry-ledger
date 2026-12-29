package com.nupurad.ledger.ledger;

import java.util.UUID;

/** An immutable posting on one account. */
public record Entry(UUID id, UUID accountId, Direction direction, long amountMinor, String currency) {
}
