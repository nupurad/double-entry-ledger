package com.nupurad.ledger.transfer;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.nupurad.ledger.ledger.Direction;
import com.nupurad.ledger.ledger.LedgerPoster;
import com.nupurad.ledger.ledger.LedgerRepository;
import com.nupurad.ledger.ledger.Leg;
import com.nupurad.ledger.ledger.PostedTransaction;
import com.nupurad.ledger.ledger.PostingRequest;
import com.nupurad.ledger.ledger.TransactionNotFoundException;
import com.nupurad.ledger.ledger.TransactionType;

@Service
public class TransferService {

    private final LedgerPoster poster;
    private final LedgerRepository ledger;

    public TransferService(LedgerPoster poster, LedgerRepository ledger) {
        this.poster = poster;
        this.ledger = ledger;
    }

    /**
     * A transfer is a two-leg transaction: debit the source, credit the
     * destination. Calling another bean's @Transactional method (not one in
     * this class) is what makes Spring's transaction proxy apply.
     */
    public PostedTransaction transfer(TransferRequest request) {
        if (request.fromAccountId().equals(request.toAccountId())) {
            throw new SameAccountTransferException(request.fromAccountId());
        }
        return poster.post(new PostingRequest(
                TransactionType.TRANSFER,
                request.currency(),
                request.description(),
                List.of(
                        new Leg(request.fromAccountId(), Direction.DEBIT, request.amountMinor()),
                        new Leg(request.toAccountId(), Direction.CREDIT, request.amountMinor()))));
    }

    public PostedTransaction get(UUID id) {
        return ledger.findTransaction(id).orElseThrow(() -> new TransactionNotFoundException(id));
    }
}
