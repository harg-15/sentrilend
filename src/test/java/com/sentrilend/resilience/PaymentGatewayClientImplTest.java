package com.sentrilend.resilience;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the resilience wrapper's behavior under real injected HTTP
 * failures via WireMock, including a direct, asserted proof of the circuit
 * breaker's OPEN transition and the resulting short-circuit.
 */
class PaymentGatewayClientImplTest {

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private PaymentGatewayClientImpl buildClient(int maxRetryAttempts, int slidingWindowSize,
                                                   int minimumNumberOfCalls) {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("payment.gateway.base-url", wireMock.baseUrl());

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .failureRateThreshold(50)
                .slidingWindowSize(slidingWindowSize)
                .minimumNumberOfCalls(minimumNumberOfCalls)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(2)
                .build();
        CircuitBreakerRegistry circuitBreakerRegistry = CircuitBreakerRegistry.of(cbConfig);

        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(maxRetryAttempts)
                .waitDuration(Duration.ofMillis(10))
                .retryExceptions(RestClientException.class)
                .build();
        RetryRegistry retryRegistry = RetryRegistry.of(retryConfig);

        BulkheadRegistry bulkheadRegistry = BulkheadRegistry.of(
                BulkheadConfig.custom().maxConcurrentCalls(10).build());

        return new PaymentGatewayClientImpl(
                RestClient.builder(), environment, circuitBreakerRegistry, retryRegistry, bulkheadRegistry);
    }

    @Test
    void verifySettlement_returnsVerified_whenGatewayRespondsSuccessfully() {
        wireMock.stubFor(get(urlEqualTo("/verify/gw-ref-1"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"verified\": true}")));

        PaymentGatewayClientImpl client = buildClient(2, 4, 4);
        PaymentVerificationResult result = client.verifySettlement("gw-ref-1");

        assertThat(result.status()).isEqualTo(PaymentVerificationResult.Status.VERIFIED);
        wireMock.verify(1, getRequestedFor(urlEqualTo("/verify/gw-ref-1")));
    }

    @Test
    void verifySettlement_retriesThenSucceeds_onOneTransientFailure() {
        wireMock.stubFor(get(urlEqualTo("/verify/gw-ref-2")).inScenario("flaky-gateway")
                .whenScenarioStateIs("Started")
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("recovered"));
        wireMock.stubFor(get(urlEqualTo("/verify/gw-ref-2")).inScenario("flaky-gateway")
                .whenScenarioStateIs("recovered")
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"verified\": true}")));

        PaymentGatewayClientImpl client = buildClient(2, 4, 4);
        PaymentVerificationResult result = client.verifySettlement("gw-ref-2");

        assertThat(result.status()).isEqualTo(PaymentVerificationResult.Status.VERIFIED);
        wireMock.verify(2, getRequestedFor(urlEqualTo("/verify/gw-ref-2")));
    }

    @Test
    void verifySettlement_opensCircuitBreaker_afterRepeatedFailures_andThenShortCircuits() {
        wireMock.stubFor(get(urlEqualTo("/verify/gw-ref-3"))
                .willReturn(aResponse().withStatus(500)));

        // maxRetryAttempts=1 (no retries) isolates the circuit breaker's
        // own call-counting from retry's — each verifySettlement() call
        // below maps to exactly one circuit-breaker-recorded outcome.
        PaymentGatewayClientImpl client = buildClient(1, 4, 4);

        for (int i = 0; i < 4; i++) {
            PaymentVerificationResult result = client.verifySettlement("gw-ref-3");
            assertThat(result.status()).isEqualTo(PaymentVerificationResult.Status.UNAVAILABLE);
        }
        wireMock.verify(4, getRequestedFor(urlEqualTo("/verify/gw-ref-3")));

        // 5th call: the circuit is now OPEN (4/4 failures >= 50% threshold
        // over a window of 4, minimumNumberOfCalls also 4) — this call
        // must be short-circuited before ever reaching WireMock.
        PaymentVerificationResult fifthResult = client.verifySettlement("gw-ref-3");
        assertThat(fifthResult.status()).isEqualTo(PaymentVerificationResult.Status.UNAVAILABLE);
        wireMock.verify(4, getRequestedFor(urlEqualTo("/verify/gw-ref-3")));
    }

    @Test
    void verifySettlement_returnsFailed_whenGatewayRespondsButReportsUnverified() {
        wireMock.stubFor(get(urlEqualTo("/verify/gw-ref-4"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"verified\": false}")));

        PaymentGatewayClientImpl client = buildClient(1, 4, 4);
        PaymentVerificationResult result = client.verifySettlement("gw-ref-4");

        assertThat(result.status()).isEqualTo(PaymentVerificationResult.Status.FAILED);
    }

    @Test
    void gatewayThatAcceptsTheCallButNeverAnswers_isGivenUpOn() {
        wireMock.stubFor(get(urlEqualTo("/verify/gw-ref-silent"))
                .willReturn(okJson("{\"verified\":true}").withFixedDelay(15_000)));

        long start = System.nanoTime();
        PaymentVerificationResult result = buildClient(1, 10, 5).verifySettlement("gw-ref-silent");

        assertThat(result.status()).isEqualTo(PaymentVerificationResult.Status.UNAVAILABLE);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(6));
    }
}
