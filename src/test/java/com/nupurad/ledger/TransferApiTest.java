package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** Exercises the real HTTP API on a random port, including the error format. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class TransferApiTest {

    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-f-]{36})\"");

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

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

        assertThat(get("/v1/accounts/" + alice).body()).contains("\"balance\":7500");
        assertThat(get("/v1/accounts/" + bob).body()).contains("\"balance\":2500");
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
                """.formatted(alice, bob));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body())
                .contains("\"code\":\"VALIDATION_FAILED\"")
                .contains("amountMinor")
                .contains("currency");
    }

    @Test
    void malformedJsonReturns400() throws Exception {
        HttpResponse<String> response = post("/v1/transfers", "{not json");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\":\"MALFORMED_REQUEST\"");
    }

    @Test
    void unknownAccountReturns404() throws Exception {
        HttpResponse<String> response = get("/v1/accounts/" + UUID.randomUUID());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("\"code\":\"ACCOUNT_NOT_FOUND\"");
    }

    private String openAccount(String name, String type) throws Exception {
        HttpResponse<String> response = post("/v1/accounts", """
                {"name":"%s","type":"%s","currency":"USD"}
                """.formatted(name, type));
        assertThat(response.statusCode()).isEqualTo(201);
        return idOf(response.body());
    }

    private HttpResponse<String> postTransfer(String from, String to, long amountMinor) throws Exception {
        return post("/v1/transfers", """
                {"fromAccountId":"%s","toAccountId":"%s","amountMinor":%d,"currency":"USD"}
                """.formatted(from, to, amountMinor));
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static String idOf(String json) {
        Matcher matcher = ID.matcher(json);
        assertThat(matcher.find()).as("response has an id: %s", json).isTrue();
        return matcher.group(1);
    }
}
