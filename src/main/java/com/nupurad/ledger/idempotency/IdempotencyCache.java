package com.nupurad.ledger.idempotency;

import java.time.Duration;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

/**
 * Redis copy of completed idempotency records, so retries are answered
 * without touching Postgres. Fail-open: if Redis is slow or down, every call
 * here logs a warning and acts as a cache miss. Postgres still guarantees
 * that a key never produces two transfers.
 */
@Component
public class IdempotencyCache {

    public static final String KEY_PREFIX = "idem:transfer:";

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCache.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final Duration ttl;

    public IdempotencyCache(StringRedisTemplate redis, JsonMapper json, IdempotencyProperties properties) {
        this.redis = redis;
        this.json = json;
        this.ttl = properties.cacheTtl();
    }

    public Optional<IdempotencyRecord> get(String key) {
        try {
            String value = redis.opsForValue().get(KEY_PREFIX + key);
            return value == null ? Optional.empty() : Optional.of(json.readValue(value, IdempotencyRecord.class));
        }
        catch (RuntimeException ex) {
            log.warn("Idempotency cache read failed, falling back to Postgres: {}", ex.toString());
            return Optional.empty();
        }
    }

    public void put(String key, IdempotencyRecord record) {
        try {
            redis.opsForValue().set(KEY_PREFIX + key, json.writeValueAsString(record), ttl);
        }
        catch (RuntimeException ex) {
            log.warn("Idempotency cache write failed; Postgres still has the record: {}", ex.toString());
        }
    }
}
