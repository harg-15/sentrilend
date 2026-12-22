package com.sentrilend.ingestion;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CsvSettlementParserTest {

    private final CsvSettlementParser parser = new CsvSettlementParser();

    @Test
    void parsesAWellFormedRow() {
        SettlementRow row = parser.parseLine("gw-txn-00001,42,10000.00,2026-01-25");

        assertThat(row.externalTransactionId()).isEqualTo("gw-txn-00001");
        assertThat(row.installmentId()).isEqualTo(42L);
        assertThat(row.amountPaid()).isEqualByComparingTo(BigDecimal.valueOf(10000.00));
        assertThat(row.paymentDate()).isEqualTo(LocalDate.of(2026, 1, 25));
    }

    @Test
    void tolerateSurroundingWhitespaceInFields() {
        SettlementRow row = parser.parseLine(" gw-txn-1 , 5 , 100.50 , 2026-02-01 ");
        assertThat(row.externalTransactionId()).isEqualTo("gw-txn-1");
        assertThat(row.installmentId()).isEqualTo(5L);
    }

    @Test
    void recognisesTheExpectedHeaderLine_caseAndSpacingInsensitive() {
        assertThat(parser.isHeaderLine("externalTransactionId,installmentId,amountPaid,paymentDate")).isTrue();
        assertThat(parser.isHeaderLine("ExternalTransactionId, InstallmentId, AmountPaid, PaymentDate")).isTrue();
        assertThat(parser.isHeaderLine("gw-txn-1,5,100.50,2026-02-01")).isFalse();
    }

    @Test
    void wrongColumnCount_isRejected() {
        assertThatThrownBy(() -> parser.parseLine("gw-txn-1,5,100.50"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("4 columns");
    }

    @Test
    void blankExternalTransactionId_isRejected() {
        assertThatThrownBy(() -> parser.parseLine(" ,5,100.50,2026-02-01"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("externalTransactionId");
    }

    @Test
    void nonNumericInstallmentId_isRejected() {
        assertThatThrownBy(() -> parser.parseLine("gw-txn-1,not-a-number,100.50,2026-02-01"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("installmentId");
    }

    @Test
    void nonNumericAmountPaid_isRejected() {
        assertThatThrownBy(() -> parser.parseLine("gw-txn-1,5,not-a-number,2026-02-01"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("amountPaid");
    }

    @Test
    void malformedPaymentDate_isRejected() {
        assertThatThrownBy(() -> parser.parseLine("gw-txn-1,5,100.50,25-01-2026"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paymentDate");
    }

    @Test
    void hugeExponentAmount_isRejectedBeforeAnyArithmetic() {
        assertThatThrownBy(() -> parser.parseLine("gw-1,1,1e999999999,2026-01-10"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("amountPaid");
    }
}
