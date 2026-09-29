package com.sentrilend.resilience;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes {@link PaymentGatewayClient} over HTTP. No logic of its own —
 * validation and resilience behavior live in the client.
 */
@RestController
@RequestMapping("/api/payment-gateway")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class PaymentGatewayController {

    private final PaymentGatewayClient paymentGatewayClient;

    @GetMapping("/verify/{externalReferenceId}")
    @PreAuthorize("hasAnyRole('RISK_ANALYST','ADMIN')")
    public PaymentVerificationResult verify(@PathVariable String externalReferenceId) {
        return paymentGatewayClient.verifySettlement(externalReferenceId);
    }
}
