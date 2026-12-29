package com.nupurad.ledger.transfer;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nupurad.ledger.idempotency.IdempotencyService;
import com.nupurad.ledger.idempotency.IdempotentResult;
import com.nupurad.ledger.idempotency.StoredResponse;
import com.nupurad.ledger.ledger.PostedTransaction;

@RestController
@RequestMapping("/v1/transfers")
public class TransferController {

    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final TransferService transfers;
    private final IdempotencyService idempotency;

    public TransferController(TransferService transfers, IdempotencyService idempotency) {
        this.transfers = transfers;
        this.idempotency = idempotency;
    }

    /**
     * Moves money. Requires an Idempotency-Key header: a retry with the same
     * key and body returns the original response (marked Idempotent-Replayed)
     * and never moves money twice.
     */
    @PostMapping
    public ResponseEntity<byte[]> create(@RequestHeader(IdempotencyService.HEADER) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        IdempotentResult result = idempotency.execute(idempotencyKey, request, () -> transfers.transfer(request));
        StoredResponse response = result.response();

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status())
                .contentType(response.isSuccess() ? MediaType.APPLICATION_JSON : MediaType.APPLICATION_PROBLEM_JSON);
        if (response.transactionId() != null) {
            builder.location(URI.create("/v1/transfers/" + response.transactionId()));
        }
        if (result.replayed()) {
            builder.header(REPLAYED_HEADER, "true");
        }
        // The stored JSON is sent byte for byte, so a replay is identical to the original.
        return builder.body(response.body().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/{id}")
    public PostedTransaction get(@PathVariable UUID id) {
        return transfers.get(id);
    }
}
