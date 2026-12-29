package com.nupurad.ledger.ledger;

import java.util.List;

/** A transaction to post: all legs share one currency, and debits must equal credits. */
public record PostingRequest(TransactionType type, String currency, String description, List<Leg> legs) {
}
