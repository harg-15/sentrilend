package com.sentrilend.scoring.strategies;

import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class PartialPaymentStrategyTest {

    private final PartialPaymentStrategy strategy = new PartialPaymentStrategy();

    private LoanInstallment due(InstallmentStatus status) {
        return LoanInstallment.builder()
                .installmentNumber(1)
                .dueDate(LocalDate.now().minusDays(1))
                .principalComponent(BigDecimal.TEN)
                .interestComponent(BigDecimal.ONE)
                .totalAmount(BigDecimal.valueOf(11))
                .status(status)
                .build();
    }

    @Test
    void noInstallmentsDueYet_scoresPerfect() {
        LoanInstallment notDue = LoanInstallment.builder()
                .installmentNumber(1).dueDate(LocalDate.now().plusMonths(1))
                .status(InstallmentStatus.PENDING).build();
        assertThat(strategy.computeScore(null, List.of(notDue), List.of())).isEqualTo(100.0);
    }

    @Test
    void nothingPaidOrPartial_scoresFifty() {
        assertThat(strategy.computeScore(null, List.of(due(InstallmentStatus.OVERDUE)), List.of()))
                .isEqualTo(50.0);
    }

    @Test
    void allDuePaidInFull_scoresPerfect() {
        assertThat(strategy.computeScore(null,
                List.of(due(InstallmentStatus.PAID), due(InstallmentStatus.PAID)), List.of()))
                .isEqualTo(100.0);
    }

    @Test
    void mixOfFullAndPartial_scoresRatioOfFullPaymentsOnly() {
        // 1 full payment out of 2 due installments -> 50%, even though the
        // second one was partially paid (partial does not count as "full").
        double score = strategy.computeScore(null,
                List.of(due(InstallmentStatus.PAID), due(InstallmentStatus.PARTIALLY_PAID)), List.of());
        assertThat(score).isCloseTo(50.0, within(0.01));
    }

    @Test
    void weight_is20() {
        assertThat(strategy.getWeight()).isEqualTo(20.0);
    }
}
