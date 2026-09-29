package com.sentrilend.scoring.strategies;

import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class OutstandingPrincipalStrategyTest {

    private final OutstandingPrincipalStrategy strategy = new OutstandingPrincipalStrategy();

    private LoanInstallment due(int principal, InstallmentStatus status) {
        return LoanInstallment.builder()
                .installmentNumber(1)
                .dueDate(LocalDate.now().minusDays(1))
                .principalComponent(BigDecimal.valueOf(principal))
                .interestComponent(BigDecimal.ONE)
                .totalAmount(BigDecimal.valueOf(principal + 1))
                .status(status)
                .build();
    }

    private LoanInstallment notYetDue(int principal) {
        return LoanInstallment.builder()
                .installmentNumber(2)
                .dueDate(LocalDate.now().plusMonths(1))
                .principalComponent(BigDecimal.valueOf(principal))
                .interestComponent(BigDecimal.ONE)
                .totalAmount(BigDecimal.valueOf(principal + 1))
                .status(InstallmentStatus.PENDING)
                .build();
    }

    @Test
    void noInstallmentsDueYet_scoresPerfect() {
        double score = strategy.computeScore(null, List.of(notYetDue(1000)), List.of());
        assertThat(score).isEqualTo(100.0);
    }

    @Test
    void allDuePrincipalCollected_scoresPerfect() {
        double score = strategy.computeScore(null,
                List.of(due(1000, InstallmentStatus.PAID), due(1000, InstallmentStatus.PAID)), List.of());
        assertThat(score).isEqualTo(100.0);
    }

    @Test
    void halfDuePrincipalCollected_scoresFifty() {
        double score = strategy.computeScore(null,
                List.of(due(1000, InstallmentStatus.PAID), due(1000, InstallmentStatus.OVERDUE)), List.of());
        assertThat(score).isCloseTo(50.0, within(0.01));
    }

    @Test
    void noneOfDuePrincipalCollected_scoresZero() {
        double score = strategy.computeScore(null,
                List.of(due(1000, InstallmentStatus.OVERDUE)), List.of());
        assertThat(score).isEqualTo(0.0);
    }

    @Test
    void weight_is15() {
        assertThat(strategy.getWeight()).isEqualTo(15.0);
    }
}
