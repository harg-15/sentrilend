package com.sentrilend.resilience;

/**
 * Flat result type returned by {@link PaymentGatewayClient}, including the
 * degraded case (UNAVAILABLE) rather than throwing — a caller that wants to
 * know "did the gateway confirm this" should never have to catch an
 * exception to find out the gateway simply couldn't be reached.
 */
public record PaymentVerificationResult(String externalReferenceId, Status status, String message) {

    public enum Status {
        VERIFIED,
        FAILED,
        UNAVAILABLE
    }

    public static PaymentVerificationResult verified(String externalReferenceId) {
        return new PaymentVerificationResult(externalReferenceId, Status.VERIFIED, "Gateway confirmed settlement");
    }

    public static PaymentVerificationResult failed(String externalReferenceId, String message) {
        return new PaymentVerificationResult(externalReferenceId, Status.FAILED, message);
    }

    public static PaymentVerificationResult unavailable(String externalReferenceId) {
        return new PaymentVerificationResult(externalReferenceId, Status.UNAVAILABLE,
                "Payment gateway unavailable (circuit open or retries exhausted) — verification deferred, not failed");
    }
}
