package com.nupurad.ledger.statement;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nupurad.ledger.account.AccountService;

/**
 * An account's statement, served from the read model rather than the ledger
 * tables. The ledger stores postings; this answers "what happened on my
 * account, and who was on the other side" without joining both sides of every
 * transaction.
 */
@RestController
public class StatementController {

    private static final int MAX_LIMIT = 500;

    private final StatementRepository statements;
    private final AccountService accounts;

    public StatementController(StatementRepository statements, AccountService accounts) {
        this.statements = statements;
        this.accounts = accounts;
    }

    @GetMapping("/v1/accounts/{id}/statement")
    public List<StatementLine> statement(@PathVariable UUID id,
            @RequestParam(defaultValue = "50") int limit) {
        accounts.get(id); // 404 for an account that does not exist, rather than an empty list
        return statements.findByAccount(id, Math.clamp(limit, 1, MAX_LIMIT));
    }
}
