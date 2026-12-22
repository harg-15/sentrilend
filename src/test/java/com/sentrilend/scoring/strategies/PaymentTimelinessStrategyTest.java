package com.sentrilend.scoring.strategies;

import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import com.sentrilend.enums.InstallmentStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class PaymentTimelinessStrategyTest {

    private final PaymentTimelinessStrategy strategy = new PaymentTimelinessStrategy();

    private LoanInstallment paidOnTime() {
        LoanInstallment installment = LoanInstallment.builder()
                .installmentNumber(1)
                .dueDate(LocalDate.now().minusDays(10))
                .status(InstallmentStatus.PAID)
                .build();
        Repayment onTime = Repayment.builder().daysLate(0).build();
        installment.setRepayments(List.of(onTime));
        return installment;
    }

    private LoanInstallment paidLate() {
        LoanInstallment installment = LoanInstallment.builder()
                .installmentNumber(2)
                .dueDate(LocalDate.now().minusDays(20))
                .status(InstallmentStatus.PAID)
                .build();
        Repayment late = Repayment.builder().daysLate(5).build();
        installment.setRepayments(List.of(late));
        return installment;
    }

    private LoanInstallment overdueNoPayment() {
        LoanInstallment installment = LoanInstallment.builder()
                .installmentNumber(3)
                .dueDate(LocalDate.now().minusDays(5))
                .status(InstallmentStatus.OVERDUE)
                .build();
        installment.setRepayments(List.of());
        return installment;
    }

    @Test
    void noInstallmentsDueYet_scoresPerfect() {
        LoanInstallment notDue = LoanInstallment.builder()
                .installmentNumber(1).dueDate(LocalDate.now().plusMonths(1))
                .status(InstallmentStatus.PENDING).repayments(List.of()).build();
        assertThat(strategy.computeScore(null, List.of(notDue), List.of())).isEqualTo(100.0);
    }

    @Test
    void allDuePaidOnTime_scoresPerfect() {
        assertThat(strategy.computeScore(null, List.of(paidOnTime(), paidOnTime()), List.of()))
                .isEqualTo(100.0);
    }

    @Test
    void paidButLate_doesNotCountAsTimely() {
        double score = strategy.computeScore(null, List.of(paidOnTime(), paidLate()), List.of());
        assertThat(score).isCloseTo(50.0, within(0.01));
    }

    @Test
    void overdueWithNoPayment_doesNotCountAsTimely() {
        double score = strategy.computeScore(null, List.of(paidOnTime(), overdueNoPayment()), List.of());
        assertThat(score).isCloseTo(50.0, within(0.01));
    }

    @Test
    void weight_is35_theHighestOfAllStrategies() {
        assertThat(strategy.getWeight()).isEqualTo(35.0);
    }

    @Test
    void installmentDueToday_isNotLateYet() {
        LoanInstallment dueToday = LoanInstallment.builder()
                .installmentNumber(1).dueDate(LocalDate.now())
                .status(com.sentrilend.enums.InstallmentStatus.PENDING).build();
        assertThat(strategy.computeScore(null, List.of(dueToday), List.of())).isEqualTo(100.0);
    }
}
