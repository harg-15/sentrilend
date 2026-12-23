package com.sentrilend.resilience;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * HTTP call to the payment gateway, wrapped with circuit breaker, retry and
 * bulkhead composed in resilience4j's recommended order: retry outermost so
 * each attempt re-checks the circuit, bulkhead innermost so it only bounds
 * concurrency of calls that actually reach the network. Every failure mode
 * returns a {@link PaymentVerificationResult} rather than throwing, so
 * callers never need a try/catch to learn the gateway was unreachable.
 */
@Service
@Slf4j
public class PaymentGatewayClientImpl implements PaymentGatewayClient {

    static final String INSTANCE_NAME = "paymentGateway";

    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final Bulkhead bulkhead;

    public PaymentGatewayClientImpl(RestClient.Builder restClientBuilder,
                                     org.springframework.core.env.Environment environment,
                                     CircuitBreakerRegistry circuitBreakerRegistry,
                                     RetryRegistry retryRegistry,
                                     BulkheadRegistry bulkheadRegistry) {
        // Without limits a gateway that accepts the call and then says nothing
        // would hold the thread for ever, and never count as a failure.
        JdkClientHttpRequestFactory http = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build());
        http.setReadTimeout(Duration.ofSeconds(2));
        this.restClient = restClientBuilder
                .requestFactory(http)
                .baseUrl(environment.getProperty("payment.gateway.base-url", "http://localhost:9999"))
                .build();
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(INSTANCE_NAME);
        this.retry = retryRegistry.retry(INSTANCE_NAME);
        this.bulkhead = bulkheadRegistry.bulkhead(INSTANCE_NAME);
    }

    @Override
    public PaymentVerificationResult verifySettlement(String externalReferenceId) {
        Supplier<PaymentVerificationResult> supplier = () -> callGateway(externalReferenceId);
        supplier = Bulkhead.decorateSupplier(bulkhead, supplier);
        supplier = CircuitBreaker.decorateSupplier(circuitBreaker, supplier);
        supplier = Retry.decorateSupplier(retry, supplier);

        try {
            return supplier.get();
        } catch (CallNotPermittedException e) {
            log.warn("Payment gateway circuit OPEN — short-circuited verification for {}", externalReferenceId);
            return PaymentVerificationResult.unavailable(externalReferenceId);
        } catch (BulkheadFullException e) {
            log.warn("Payment gateway bulkhead full — rejected verification for {}", externalReferenceId);
            return PaymentVerificationResult.unavailable(externalReferenceId);
        } catch (Exception e) {
            log.warn("Payment gateway verification failed for {} after retries: {}",
                    externalReferenceId, e.getMessage());
            return PaymentVerificationResult.unavailable(externalReferenceId);
        }
    }

    private PaymentVerificationResult callGateway(String externalReferenceId) {
        try {
            GatewayVerifyResponse response = restClient.get()
                    .uri("/verify/{ref}", externalReferenceId)
                    .retrieve()
                    .body(GatewayVerifyResponse.class);

            if (response == null || !response.verified()) {
                return PaymentVerificationResult.failed(externalReferenceId,
                        "Gateway reported settlement not found or unverified");
            }
            return PaymentVerificationResult.verified(externalReferenceId);
        } catch (RestClientException e) {
            // Re-thrown, not swallowed here: Retry needs to see this
            // exception to count it as a failed attempt. It's only
            // converted to an UNAVAILABLE result once retries (and the
            // circuit breaker) have had their say, in verifySettlement.
            throw e;
        }
    }

    private record GatewayVerifyResponse(boolean verified) {}
}
