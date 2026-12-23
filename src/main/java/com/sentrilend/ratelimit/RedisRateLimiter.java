package com.sentrilend.ratelimit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Token-bucket rate limiting via Redisson's RRateLimiter — shared across all
 * app instances (the bucket lives in Redis, not in-process), so the limit
 * is a real fleet-wide cap, not "N per second per instance." Used to
 * protect the settlement-upload and repayment-recording endpoints from a
 * misbehaving or retry-storming client — see web/RateLimitFilter.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class RedisRateLimiter {

    private static final String KEY_PREFIX = "sentrilend:ratelimit:";

    private static final Duration RETRY_AFTER = Duration.ofSeconds(30);

    private final RedissonClient redissonClient;
    private volatile long skipUntil = System.nanoTime();

    /**
     * @param key              identifies the limiter (typically the route
     *                         being protected, e.g. "settlements-upload").
     * @param permitsPerSecond the overall rate across all instances.
     * @return true if a permit was available and consumed, false if the
     *         caller should be rejected (HTTP 429).
     */
    public boolean tryAcquire(String key, long permitsPerSecond) {
        if (System.nanoTime() - skipUntil < 0) {
            return true;
        }
        try {
            return tryAcquireFromRedis(key, permitsPerSecond);
        } catch (RedisException e) {
            // Better to serve a few extra requests than to refuse every login.
            // Leave Redis alone for a while, so each request doesn't wait for
            // the same timeout.
            skipUntil = System.nanoTime() + RETRY_AFTER.toNanos();
            log.warn("Redis unavailable, not rate limiting {}: {}", key, e.getMessage());
            return true;
        }
    }

    private boolean tryAcquireFromRedis(String key, long permitsPerSecond) {
        RRateLimiter limiter = redissonClient.getRateLimiter(KEY_PREFIX + key + ":" + permitsPerSecond);
        // Idempotent: only actually sets the rate the first time any
        // instance calls it for this key (Redis holds the configured rate
        // already after that) — safe to call on every request. The rate is
        // part of the key, so changing it in the code starts a new limiter
        // instead of silently keeping the old rate.
        limiter.trySetRate(RateType.OVERALL, permitsPerSecond, Duration.ofSeconds(1));
        return limiter.tryAcquire(1);
    }
}
