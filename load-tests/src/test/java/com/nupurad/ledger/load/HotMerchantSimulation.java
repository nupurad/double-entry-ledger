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
 * The hot-account scenario: most payments go to one merchant, the way they do
 * on a sale day. Run it with MERCHANT_SHARDS=1 and again with MERCHANT_SHARDS=16
 * to measure what sharding buys.
 *
 * <p>Environment variables (the Gatling JVM inherits them):
 * <ul>
 * <li>BASE_URL (default http://localhost:8080)</li>
 * <li>MERCHANT_SHARDS: rows the merchant's balance is split across (default 1, meaning unsharded)</li>
 * <li>HOT_RATIO: share of transfers that credit the merchant (default 0.8)</li>
 * <li>ACCOUNTS: paying wallets (default 1000)</li>
 * <li>TARGET_RPS (default 500), RAMP_SECONDS (default 30), HOLD_SECONDS (default 60)</li>
 * </ul>
 */
public class HotMerchantSimulation extends Simulation {

    private static final String BASE_URL = env("BASE_URL", "http://localhost:8080");
    private static final int MERCHANT_SHARDS = Integer.parseInt(env("MERCHANT_SHARDS", "1"));
    private static final double HOT_RATIO = Double.parseDouble(env("HOT_RATIO", "0.8"));
    private static final int ACCOUNTS = Integer.parseInt(env("ACCOUNTS", "1000"));
    private static final double TARGET_RPS = Double.parseDouble(env("TARGET_RPS", "500"));
    private static final int RAMP_SECONDS = Integer.parseInt(env("RAMP_SECONDS", "30"));
    private static final int HOLD_SECONDS = Integer.parseInt(env("HOLD_SECONDS", "60"));

    private static final long STARTING_BALANCE = 1_000_000_000L;

    private volatile List<String> wallets = List.of();
    private volatile String merchant;

    private final HttpProtocolBuilder httpProtocol = http
            .baseUrl(BASE_URL)
            .acceptHeader("application/json")
            .contentTypeHeader("application/json")
            .shareConnections();

    private final ScenarioBuilder payments = scenario("Payments to a hot merchant")
            .feed(Stream.generate(this::randomPayment).iterator())
            .exec(http("POST /v1/transfers")
                    .post("/v1/transfers")
                    .header("Idempotency-Key", "#{key}")
                    .body(StringBody("""
                            {"fromAccountId":"#{from}","toAccountId":"#{to}","amountMinor":#{amount},"currency":"USD"}"""))
                    .check(status().is(201)));

    {
        setUp(payments.injectOpen(
                        rampUsersPerSec(10).to(TARGET_RPS).during(RAMP_SECONDS),
                        constantUsersPerSec(TARGET_RPS).during(HOLD_SECONDS)))
                .protocols(httpProtocol);
    }

    @Override
    public void before() {
        System.out.printf("Setting up %d wallets and a merchant across %d shard(s) at %s ...%n",
                ACCOUNTS, MERCHANT_SHARDS, BASE_URL);
        LedgerSetup setup = new LedgerSetup(BASE_URL);
        wallets = setup.fundedWallets(ACCOUNTS, STARTING_BALANCE);
        merchant = setup.openAccount("Hot merchant", "LIABILITY", MERCHANT_SHARDS);
        System.out.printf("Load: %.0f%% of transfers credit the merchant, ramping to %.0f/s then holding %ds%n",
                HOT_RATIO * 100, TARGET_RPS, HOLD_SECONDS);
    }

    private Map<String, Object> randomPayment() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int from = random.nextInt(wallets.size());
        String to;
        if (random.nextDouble() < HOT_RATIO) {
            to = merchant;
        }
        else {
            int other = random.nextInt(wallets.size() - 1);
            to = wallets.get(other >= from ? other + 1 : other);
        }
        return Map.of(
                "key", UUID.randomUUID().toString(),
                "from", wallets.get(from),
                "to", to,
                "amount", 1 + random.nextInt(100));
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
