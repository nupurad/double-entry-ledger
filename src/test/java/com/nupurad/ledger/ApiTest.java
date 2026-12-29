package com.nupurad.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** Base class for tests that call the real HTTP API on a random port. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ledger.outbox.relay-enabled=false",
        "spring.kafka.listener.auto-startup=false" })
@Import(TestcontainersConfiguration.class)
public abstract class ApiTest {

    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-f-]{36})\"");
    private static final Pattern BALANCE = Pattern.compile("\"balance\"\\s*:\\s*(-?\\d+)");

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    protected String openAccount(String name, String type) throws Exception {
        HttpResponse<String> response = post("/v1/accounts", """
                {"name":"%s","type":"%s","currency":"USD"}
                """.formatted(name, type));
        assertThat(response.statusCode()).isEqualTo(201);
        return idOf(response.body());
    }

    /** A transfer with a fresh Idempotency-Key. */
    protected HttpResponse<String> postTransfer(String from, String to, long amountMinor) throws Exception {
        return postTransfer(UUID.randomUUID().toString(), from, to, amountMinor);
    }

    protected HttpResponse<String> postTransfer(String idempotencyKey, String from, String to, long amountMinor)
            throws Exception {
        return post("/v1/transfers", """
                {"fromAccountId":"%s","toAccountId":"%s","amountMinor":%d,"currency":"USD"}
                """.formatted(from, to, amountMinor), "Idempotency-Key", idempotencyKey);
    }

    protected long balanceOf(String accountId) throws Exception {
        Matcher matcher = BALANCE.matcher(get("/v1/accounts/" + accountId).body());
        assertThat(matcher.find()).isTrue();
        return Long.parseLong(matcher.group(1));
    }

    /** POST with optional header name/value pairs. */
    protected HttpResponse<String> post(String path, String json, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    protected static String idOf(String json) {
        Matcher matcher = ID.matcher(json);
        assertThat(matcher.find()).as("response has an id: %s", json).isTrue();
        return matcher.group(1);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
