package com.nupurad.ledger.ledger;

/** How concurrent balance updates are kept correct. Chosen at startup with {@code ledger.concurrency.strategy}. */
public enum ConcurrencyStrategy {

    /** One conditional UPDATE per account: Postgres checks funds and writes in a single statement. */
    ATOMIC,

    /** Lock the rows first (SELECT ... FOR NO KEY UPDATE), check funds in Java, then write. */
    PESSIMISTIC,

    /** Read without locks, write only if the row's version is unchanged; retry on conflict. */
    OPTIMISTIC
}
