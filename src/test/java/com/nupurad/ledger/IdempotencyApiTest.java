package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.nupurad.ledger.idempotency.IdempotencyCache;

/** Retries with an Idempotency-Key never move money twice and always get the first answer. */
class IdempotencyApiTest extends ApiTest {

    private static final String REPLAYED = "Idempotent-Replayed";

    @Autowired
    private StringRedisTemplate redis;

    @Test
    void retryWithSameKeyReplaysTheOriginalResponseAndPostsOnce() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");
        String bob = openAccount("Bob wallet", "LIABILITY");
        postTransfer(cash, alice, 10_000);
        String key = UUID.randomUUID().toString();

        HttpResponse<String> first = postTransfer(key, alice, bob, 2_500);
        HttpResponse<String> retry = postTransfer(key, alice, bob, 2_500);

        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(first.headers().firstValue(REPLAYED)).isEmpty();
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.headers().firstValue(REPLAYED)).hasValue("true");
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(retry.headers().firstValue("Location")).isEqualTo(first.headers().firstValue("Location"));
        assertThat(balanceOf(alice)).isEqualTo(7_500);
        assertThat(balanceOf(bob)).isEqualTo(2_500);
    }

    @Test
    void replayFallsBackToPostgresWhenRedisHasNoCopy() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");
        String key = UUID.randomUUID().toString();

        HttpResponse<String> first = postTransfer(key, cash, alice, 1_000);
        assertThat(redis.hasKey(IdempotencyCache.KEY_PREFIX + key)).isTrue();
        redis.delete(IdempotencyCache.KEY_PREFIX + key); // simulate eviction or a Redis restart

        HttpResponse<String> retry = postTransfer(key, cash, alice, 1_000);

        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.headers().firstValue(REPLAYED)).hasValue("true");
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(balanceOf(alice)).isEqualTo(1_000);
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");
        String key = UUID.randomUUID().toString();

        assertThat(postTransfer(key, cash, alice, 100).statusCode()).isEqualTo(201);
        HttpResponse<String> reused = postTransfer(key, cash, alice, 200);

        assertThat(reused.statusCode()).isEqualTo(422);
        assertThat(reused.body()).contains("\"code\":\"IDEMPOTENCY_KEY_REUSED\"");
        assertThat(balanceOf(alice)).isEqualTo(100);
    }

    @Test
    void businessErrorIsReplayedEvenAfterFundsArrive() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");
        String bob = openAccount("Bob wallet", "LIABILITY");
        String key = UUID.randomUUID().toString();

        HttpResponse<String> first = postTransfer(key, alice, bob, 500);
        assertThat(first.statusCode()).isEqualTo(422);
        assertThat(first.body()).contains("\"code\":\"INSUFFICIENT_FUNDS\"");

        postTransfer(cash, alice, 1_000); // Alice can now afford it...
        HttpResponse<String> retry = postTransfer(key, alice, bob, 500);

        // ...but the same key still gets the same answer. A new attempt needs a new key.
        assertThat(retry.statusCode()).isEqualTo(422);
        assertThat(retry.headers().firstValue(REPLAYED)).hasValue("true");
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(balanceOf(alice)).isEqualTo(1_000);
        assertThat(balanceOf(bob)).isZero();
    }

    @Test
    void missingKeyIsRejected() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");

        HttpResponse<String> response = post("/v1/transfers", """
                {"fromAccountId":"%s","toAccountId":"%s","amountMinor":100,"currency":"USD"}
                """.formatted(cash, alice));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\":\"IDEMPOTENCY_KEY_REQUIRED\"");
        assertThat(balanceOf(alice)).isZero();
    }

    @Test
    void malformedKeyIsRejected() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");

        for (String badKey : List.of("has space", "x".repeat(256))) {
            HttpResponse<String> response = postTransfer(badKey, cash, alice, 100);
            assertThat(response.statusCode()).as(badKey).isEqualTo(400);
            assertThat(response.body()).contains("\"code\":\"INVALID_IDEMPOTENCY_KEY\"");
        }
        assertThat(balanceOf(alice)).isZero();
    }

    @Test
    void concurrentRetriesWithTheSameKeyPostExactlyOnce() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");
        String bob = openAccount("Bob wallet", "LIABILITY");
        postTransfer(cash, alice, 10_000);
        String key = UUID.randomUUID().toString();

        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpResponse<String>>> responses = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                responses.add(executor.submit(() -> {
                    start.await();
                    return postTransfer(key, alice, bob, 2_500);
                }));
            }
            start.countDown();
        }

        String firstBody = responses.getFirst().get().body();
        for (Future<HttpResponse<String>> response : responses) {
            assertThat(response.get().statusCode()).isEqualTo(201);
            assertThat(response.get().body()).isEqualTo(firstBody);
        }
        assertThat(balanceOf(alice)).isEqualTo(7_500);
        assertThat(balanceOf(bob)).isEqualTo(2_500);
    }
}
