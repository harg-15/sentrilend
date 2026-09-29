package com.sentrilend.ingestion;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One successfully parsed row of a settlement CSV. externalTransactionId is
 * the payment gateway/NACH clearing reference — this is what
 * RepaymentService.recordRepaymentIdempotent keys its duplicate detection
 * on (see V3__repayment_idempotency.sql).
 */
public record SettlementRow(
        String externalTransactionId,
        Long installmentId,
        BigDecimal amountPaid,
        LocalDate paymentDate
) {
}
