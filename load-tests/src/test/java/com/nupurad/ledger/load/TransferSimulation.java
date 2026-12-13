package com.nupurad.ledger.load;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;

/**
 * Open-model load test: transfers arrive at a fixed rate whether or not the
 * server keeps up, like real traffic (a closed model would hide slowdowns).
 *
 * <p>Configured with environment variables, which Gatling's forked JVM inherits:
 * <ul>
 * <li>BASE_URL (default http://localhost:8080)</li>
 * <li>ACCOUNTS: wallets to transfer between (default 1000). Use about 10 for a high-contention run.</li>
 * <li>TARGET_RPS: transfers per second at full load (default 1000)</li>
 * <li>RAMP_SECONDS (default 30) and HOLD_SECONDS (default 60)</li>
 * </ul>
 */
public class TransferSimulation extends Simulation {

    private static final String BASE_URL = env("BASE_URL", "http://localhost:8080");
    private static final int ACCOUNTS = Integer.parseInt(env("ACCOUNTS", "1000"));
    private static final double TARGET_RPS = Double.parseDouble(env("TARGET_RPS", "1000"));
    private static final int RAMP_SECONDS = Integer.parseInt(env("RAMP_SECONDS", "30"));
    private static final int HOLD_SECONDS = Integer.parseInt(env("HOLD_SECONDS", "60"));

    /** $10M per wallet: large enough that overdrafts never skew a run. */
    private static final long STARTING_BALANCE = 1_000_000_000L;

    private volatile List<String> wallets = List.of();

    private final HttpProtocolBuilder httpProtocol = http
            .baseUrl(BASE_URL)
            .acceptHeader("application/json")
            .contentTypeHeader("application/json")
            .shareConnections(); // one connection pool for all virtual users, like a real client

    private final ScenarioBuilder transfers = scenario("Transfers")
            .feed(Stream.generate(this::randomTransfer).iterator())
            .exec(http("POST /v1/transfers")
                    .post("/v1/transfers")
                    .header("Idempotency-Key", "#{key}")
                    .body(StringBody("""
                            {"fromAccountId":"#{from}","toAccountId":"#{to}","amountMinor":#{amount},"currency":"USD"}"""))
                    .check(status().is(201)));

    {
        setUp(transfers.injectOpen(
                        rampUsersPerSec(10).to(TARGET_RPS).during(RAMP_SECONDS),
                        constantUsersPerSec(TARGET_RPS).during(HOLD_SECONDS)))
                .protocols(httpProtocol);
    }

    @Override
    public void before() {
        System.out.printf("Setting up %d funded wallets at %s ...%n", ACCOUNTS, BASE_URL);
        wallets = new LedgerSetup(BASE_URL).fundedWallets(ACCOUNTS, STARTING_BALANCE);
        System.out.printf("Load: ramp to %.0f transfers/s over %ds, hold for %ds%n",
                TARGET_RPS, RAMP_SECONDS, HOLD_SECONDS);
    }

    private Map<String, Object> randomTransfer() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int from = random.nextInt(wallets.size());
        int to = random.nextInt(wallets.size() - 1);
        if (to >= from) {
            to++; // never the same account on both sides
        }
        return Map.of(
                "key", UUID.randomUUID().toString(),
                "from", wallets.get(from),
                "to", wallets.get(to),
                "amount", 1 + random.nextInt(100));
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
