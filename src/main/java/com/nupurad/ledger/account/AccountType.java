package com.nupurad.ledger.account;

import com.nupurad.ledger.ledger.Direction;

/**
 * The five account types of double-entry bookkeeping. Each has a normal
 * balance: the side that increases it. Assets and expenses grow with debits;
 * liabilities, equity and revenue grow with credits.
 */
public enum AccountType {
    ASSET(Direction.DEBIT),
    LIABILITY(Direction.CREDIT),
    EQUITY(Direction.CREDIT),
    REVENUE(Direction.CREDIT),
    EXPENSE(Direction.DEBIT);

    private final Direction normalBalance;

    AccountType(Direction normalBalance) {
        this.normalBalance = normalBalance;
    }

    public Direction normalBalance() {
        return normalBalance;
    }

    /** How an entry changes this account's stored balance: up on its normal side, down on the other. */
    public long balanceChange(Direction direction, long amount) {
        return direction == normalBalance ? amount : -amount;
    }
}
