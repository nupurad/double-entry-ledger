package com.nupurad.ledger.invariant;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Runs the ledger-wide invariant check on demand. POST rather than GET: it is
 * an expensive operation to trigger, not a cheap resource to read.
 */
@RestController
@RequestMapping("/admin/invariants")
public class InvariantController {

    private final InvariantChecker checker;

    public InvariantController(InvariantChecker checker) {
        this.checker = checker;
    }

    /** Returns 200 when the ledger adds up, 409 when it does not, with the detail either way. */
    @PostMapping("/check")
    public ResponseEntity<InvariantReport> check() {
        InvariantReport report = checker.check();
        return ResponseEntity.status(report.holds() ? HttpStatus.OK : HttpStatus.CONFLICT).body(report);
    }
}
