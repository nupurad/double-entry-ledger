package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Exercises the real HTTP API, including the error format. */
class TransferApiTest extends ApiTest {

    @Test
    void topUpTransferAndReadBack() throws Exception {
        String cash = openAccount("Platform cash", "ASSET");
        String alice = openAccount("Alice wallet", "LIABILITY");
        String bob = openAccount("Bob wallet", "LIABILITY");

        assertThat(postTransfer(cash, alice, 10_000).statusCode()).isEqualTo(201);
        HttpResponse<String> payment = postTransfer(alice, bob, 2_500);
        assertThat(payment.statusCode()).isEqualTo(201);
        assertThat(payment.headers().firstValue("Location")).hasValueSatisfying(
                location -> assertThat(location).startsWith("/v1/transfers/"));
        assertThat(payment.body()).contains("\"status\":\"POSTED\"");

        assertThat(balanceOf(alice)).isEqualTo(7_500);
        assertThat(balanceOf(bob)).isEqualTo(2_500);
        assertThat(get("/v1/transfers/" + idOf(payment.body())).statusCode()).isEqualTo(200);
    }

    @Test
    void overdraftReturns422WithMachineReadableCode() throws Exception {
        String alice = openAccount("Alice wallet", "LIABILITY");
        String bob = openAccount("Bob wallet", "LIABILITY");

        HttpResponse<String> response = postTransfer(alice, bob, 100);

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).contains("application/problem+json"));
        assertThat(response.body()).contains("\"code\":\"INSUFFICIENT_FUNDS\"");
    }

    @Test
    void invalidRequestReturns400WithFieldErrors() throws Exception {
        String alice = openAccount("Alice wallet", "LIABILITY");
        String bob = openAccount("Bob wallet", "LIABILITY");

        HttpResponse<String> response = post("/v1/transfers", """
                {"fromAccountId":"%s","toAccountId":"%s","amountMinor":-5,"currency":"usd"}
                """.formatted(alice, bob), "Idempotency-Key", UUID.randomUUID().toString());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body())
                .contains("\"code\":\"VALIDATION_FAILED\"")
                .contains("amountMinor")
                .contains("currency");
    }

    @Test
    void malformedJsonReturns400() throws Exception {
        HttpResponse<String> response = post("/v1/transfers", "{not json",
                "Idempotency-Key", UUID.randomUUID().toString());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\":\"MALFORMED_REQUEST\"");
    }

    @Test
    void unknownAccountReturns404() throws Exception {
        HttpResponse<String> response = get("/v1/accounts/" + UUID.randomUUID());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("\"code\":\"ACCOUNT_NOT_FOUND\"");
    }
}
