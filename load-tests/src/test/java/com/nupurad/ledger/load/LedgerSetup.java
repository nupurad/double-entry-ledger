package com.nupurad.ledger.load;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Creates and funds the accounts a load test transfers between, through the public API. */
final class LedgerSetup {

    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-f-]{36})\"");

    private final HttpClient http = HttpClient.newHttpClient();
    private final String baseUrl;

    LedgerSetup(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    /** Opens a platform cash account and {@code count} wallets, each funded with {@code balance} cents. */
    List<String> fundedWallets(int count, long balance) {
        String cash = openAccount("Load-test cash", "ASSET", 1);
        List<String> wallets = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String wallet = openAccount("Load-test wallet " + i, "LIABILITY", 1);
            fund(cash, wallet, balance);
            wallets.add(wallet);
        }
        return wallets;
    }

    String openAccount(String name, String type, int shardCount) {
        String body = send("/v1/accounts", """
                {"name":"%s","type":"%s","currency":"USD","shardCount":%d}
                """.formatted(name, type, shardCount), 201);
        Matcher matcher = ID.matcher(body);
        if (!matcher.find()) {
            throw new IllegalStateException("No id in response: " + body);
        }
        return matcher.group(1);
    }

    void fund(String cashAccount, String target, long amountMinor) {
        send("/v1/transfers", """
                {"fromAccountId":"%s","toAccountId":"%s","amountMinor":%d,"currency":"USD"}
                """.formatted(cashAccount, target, amountMinor), 201);
    }

    private String send(String path, String json, int expectedStatus) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != expectedStatus) {
                throw new IllegalStateException("Setup call " + path + " returned " + response.statusCode()
                        + ": " + response.body());
            }
            return response.body();
        }
        catch (java.io.IOException ex) {
            throw new IllegalStateException("Is the ledger running at " + baseUrl + "?", ex);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
