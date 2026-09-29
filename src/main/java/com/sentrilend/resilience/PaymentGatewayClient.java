package com.sentrilend.resilience;

/**
 * Simulates verifying a settlement against an external payment gateway
 * (the Razorpay/Cashfree-style call a real settlement pipeline would make).
 * No real gateway exists here — {@link PaymentGatewayClientImpl} calls a
 * configurable HTTP endpoint (payment.gateway.base-url) purely so the
 * resilience wrapper (circuit breaker + retry + bulkhead) has a genuine
 * network call to protect, the same reason a WireMock stub is used to test
 * it rather than an in-process fake.
 */
public interface PaymentGatewayClient {

    PaymentVerificationResult verifySettlement(String externalReferenceId);
}
