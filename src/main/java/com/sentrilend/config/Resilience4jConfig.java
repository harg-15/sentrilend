package com.sentrilend.config;

import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClientException;

import java.time.Duration;

/**
 * Circuit breaker, retry and bulkhead registries for
 * {@link com.sentrilend.resilience.PaymentGatewayClient}, built with
 * resilience4j's core config API directly rather than a Spring Boot
 * starter, composed programmatically in the client instead of via
 * annotations. Each registry's metrics are bound to the application's
 * {@link MeterRegistry} so circuit breaker state, retry attempts and
 * bulkhead saturation are exposed on {@code /actuator/prometheus}
 * alongside every other metric.
 */
@Configuration
@RequiredArgsConstructor
public class Resilience4jConfig {

    private final MeterRegistry meterRegistry;

    @Value("${resilience.payment-gateway.failure-rate-threshold:50}")
    private float failureRateThreshold;

    @Value("${resilience.payment-gateway.sliding-window-size:10}")
    private int slidingWindowSize;

    @Value("${resilience.payment-gateway.minimum-number-of-calls:5}")
    private int minimumNumberOfCalls;

    @Value("${resilience.payment-gateway.wait-duration-in-open-state-seconds:5}")
    private long waitDurationInOpenStateSeconds;

    @Value("${resilience.payment-gateway.max-retry-attempts:3}")
    private int maxRetryAttempts;

    @Value("${resilience.payment-gateway.retry-wait-duration-millis:200}")
    private long retryWaitDurationMillis;

    @Value("${resilience.payment-gateway.max-concurrent-calls:10}")
    private int maxConcurrentCalls;

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(failureRateThreshold)
                .slidingWindowSize(slidingWindowSize)
                .minimumNumberOfCalls(minimumNumberOfCalls)
                .waitDurationInOpenState(Duration.ofSeconds(waitDurationInOpenStateSeconds))
                .permittedNumberOfCallsInHalfOpenState(3)
                .build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    @Bean
    public RetryRegistry retryRegistry() {
        RetryConfig config = RetryConfig.custom()
                .maxAttempts(maxRetryAttempts)
                .waitDuration(Duration.ofMillis(retryWaitDurationMillis))
                .retryExceptions(RestClientException.class)
                // Retrying a call the circuit breaker has already refused
                // would just hammer an open circuit for no benefit — the
                // circuit breaker's own wait-duration-in-open-state is the
                // correct backoff for that case, not this retry's.
                .ignoreExceptions(CallNotPermittedException.class)
                .build();
        RetryRegistry registry = RetryRegistry.of(config);
        TaggedRetryMetrics.ofRetryRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    @Bean
    public BulkheadRegistry bulkheadRegistry() {
        BulkheadConfig config = BulkheadConfig.custom()
                .maxConcurrentCalls(maxConcurrentCalls)
                .build();
        BulkheadRegistry registry = BulkheadRegistry.of(config);
        TaggedBulkheadMetrics.ofBulkheadRegistry(registry).bindTo(meterRegistry);
        return registry;
    }
}
