package com.nupurad.ledger.account;

import java.net.URI;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/accounts")
public class AccountController {

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    public ResponseEntity<Account> open(@Valid @RequestBody OpenAccountRequest request) {
        Account account = accounts.open(request);
        return ResponseEntity.created(URI.create("/v1/accounts/" + account.id())).body(account);
    }

    @GetMapping("/{id}")
    public Account get(@PathVariable UUID id) {
        return accounts.get(id);
    }

    /** Splits a hot account's balance across several rows. Not reversible. */
    @PostMapping("/{id}/shards")
    public Account shard(@PathVariable UUID id, @Valid @RequestBody ShardAccountRequest request) {
        return accounts.shard(id, request);
    }
}
