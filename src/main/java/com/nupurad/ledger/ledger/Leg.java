package com.nupurad.ledger.ledger;

import java.util.UUID;

/** One side of a transaction to be posted: debit or credit an account by an amount in minor units. */
public record Leg(UUID accountId, Direction direction, long amount) {
}
