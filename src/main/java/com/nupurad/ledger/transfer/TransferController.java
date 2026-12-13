package com.nupurad.ledger.transfer;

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

import com.nupurad.ledger.ledger.PostedTransaction;

@RestController
@RequestMapping("/v1/transfers")
public class TransferController {

    private final TransferService transfers;

    public TransferController(TransferService transfers) {
        this.transfers = transfers;
    }

    @PostMapping
    public ResponseEntity<PostedTransaction> create(@Valid @RequestBody TransferRequest request) {
        PostedTransaction posted = transfers.transfer(request);
        return ResponseEntity.created(URI.create("/v1/transfers/" + posted.id())).body(posted);
    }

    @GetMapping("/{id}")
    public PostedTransaction get(@PathVariable UUID id) {
        return transfers.get(id);
    }
}
