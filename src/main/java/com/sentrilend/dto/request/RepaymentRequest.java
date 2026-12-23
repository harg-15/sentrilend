package com.sentrilend.dto.request;

import jakarta.validation.constraints.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class RepaymentRequest {
    @NotNull
    private Long installmentId;
    @NotNull @DecimalMin("1.0") @Digits(integer = 13, fraction = 2)
    private BigDecimal amountPaid;
    @NotNull
    private LocalDate paymentDate;

    // Optional. Set by callers that can arrive more than once for the same
    // real-world event (payment gateway webhook retries, settlement file
    // re-uploads) so recordRepaymentIdempotent can detect and safely ignore
    // duplicates. Optional for POST /api/repayments, where it makes retries safe.
    @Size(max = 255)
    private String externalReferenceId;
}
