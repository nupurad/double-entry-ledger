package com.nupurad.ledger.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.nupurad.ledger.common.ApiErrors;
import com.nupurad.ledger.common.ApiException;
import com.nupurad.ledger.ledger.PostedTransaction;

import tools.jackson.databind.json.JsonMapper;

/**
 * Makes a money-moving request safe to retry: the same Idempotency-Key with
 * the same body always gets the first response back, and never moves money
 * twice.
 *
 * <p>How one request runs:
 * <ol>
 * <li>Redis has the key: replay it (fast path, no database work).</li>
 * <li>Otherwise, in ONE database transaction: claim the key, run the action
 * inside a savepoint, store its response, commit. A business error (4xx)
 * rolls back only the savepoint, so the key and its error response still
 * commit and are replayed on retry.</li>
 * <li>A concurrent request with the same key waits on the key's row, then
 * replays the response the first one committed.</li>
 * <li>After commit, copy the record to Redis.</li>
 * </ol>
 */
@Service
public class IdempotencyService {

    public static final String HEADER = "Idempotency-Key";

    private static final Pattern VALID_KEY = Pattern.compile("[\\x21-\\x7E]{1,255}");

    private final IdempotencyRepository repository;
    private final IdempotencyCache cache;
    private final JsonMapper json;
    private final TransactionTemplate transaction;
    private final TransactionTemplate savepoint;

    public IdempotencyService(IdempotencyRepository repository, IdempotencyCache cache, JsonMapper json,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.cache = cache;
        this.json = json;
        this.transaction = new TransactionTemplate(transactionManager);
        this.savepoint = new TransactionTemplate(transactionManager);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    public IdempotentResult execute(String key, Object request, Supplier<PostedTransaction> action) {
        if (key == null || !VALID_KEY.matcher(key).matches()) {
            throw new InvalidIdempotencyKeyException();
        }
        String requestHash = sha256(json.writeValueAsString(request));

        Optional<IdempotencyRecord> cached = cache.get(key);
        if (cached.isPresent()) {
            return replay(cached.get(), requestHash);
        }

        IdempotentResult result = transaction.execute(status -> {
            if (!repository.claim(key, requestHash)) {
                IdempotencyRecord existing = repository.find(key)
                        .orElseThrow(() -> new IllegalStateException("Claimed key vanished: " + key));
                return replay(existing, requestHash);
            }
            StoredResponse response = runInSavepoint(action);
            repository.complete(key, response);
            return new IdempotentResult(response, false);
        });

        // Only reached after the database transaction committed.
        cache.put(key, new IdempotencyRecord(requestHash, result.response()));
        return result;
    }

    private StoredResponse runInSavepoint(Supplier<PostedTransaction> action) {
        try {
            PostedTransaction posted = savepoint.execute(status -> action.get());
            return new StoredResponse(HttpStatus.CREATED.value(), json.writeValueAsString(posted), posted.id());
        }
        catch (ApiException ex) {
            // Savepoint already rolled back: no entries or balance changes remain.
            return new StoredResponse(ex.status().value(),
                    json.writeValueAsString(ApiErrors.toProblemDetail(ex)), null);
        }
    }

    private static IdempotentResult replay(IdempotencyRecord record, String requestHash) {
        if (!record.requestHash().equals(requestHash)) {
            throw new IdempotencyKeyReusedException();
        }
        return new IdempotentResult(record.response(), true);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is always available in the JDK", ex);
        }
    }
}
