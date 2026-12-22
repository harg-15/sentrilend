package com.sentrilend.scoring.strategies;

import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OverdueStreakStrategyTest {

    private final OverdueStreakStrategy strategy = new OverdueStreakStrategy();

    private LoanInstallment installment(int number, InstallmentStatus status) {
        return LoanInstallment.builder()
                .installmentNumber(number)
                .dueDate(LocalDate.now().minusMonths(6 - number))
                .principalComponent(BigDecimal.TEN)
                .interestComponent(BigDecimal.ONE)
                .totalAmount(BigDecimal.valueOf(11))
                .status(status)
                .build();
    }

    @Test
    void noOverdueStreak_scoresPerfect() {
        List<LoanInstallment> installments = List.of(
                installment(1, InstallmentStatus.PAID),
                installment(2, InstallmentStatus.PAID),
                installment(3, InstallmentStatus.PAID)
        );
        assertThat(strategy.computeScore(null, installments, List.of())).isEqualTo(100.0);
    }

    @Test
    void oneConsecutiveOverdue_scores70() {
        List<LoanInstallment> installments = List.of(
                installment(1, InstallmentStatus.PAID),
                installment(2, InstallmentStatus.PAID),
                installment(3, InstallmentStatus.OVERDUE)
        );
        assertThat(strategy.computeScore(null, installments, List.of())).isEqualTo(70.0);
    }

    @Test
    void installmentDueToday_doesNotResetTheStreak() {
        LoanInstallment dueToday = installment(4, InstallmentStatus.PENDING);
        dueToday.setDueDate(LocalDate.now());
        List<LoanInstallment> installments = List.of(
                installment(1, InstallmentStatus.OVERDUE),
                installment(2, InstallmentStatus.OVERDUE),
                installment(3, InstallmentStatus.OVERDUE),
                dueToday);
        assertThat(strategy.computeScore(null, installments, List.of())).isEqualTo(15.0);
    }

    @Test
    void twoConsecutiveOverdue_scores40() {
        List<LoanInstallment> installments = List.of(
                installment(1, InstallmentStatus.PAID),
                installment(2, InstallmentStatus.PARTIALLY_PAID),
                installment(3, InstallmentStatus.OVERDUE)
        );
        assertThat(strategy.computeScore(null, installments, List.of())).isEqualTo(40.0);
    }

    @Test
    void fourOrMoreConsecutiveOverdue_scoresZero() {
        List<LoanInstallment> installments = List.of(
                installment(1, InstallmentStatus.OVERDUE),
                installment(2, InstallmentStatus.OVERDUE),
                installment(3, InstallmentStatus.OVERDUE),
                installment(4, InstallmentStatus.OVERDUE)
        );
        assertThat(strategy.computeScore(null, installments, List.of())).isEqualTo(0.0);
    }

    @Test
    void streakBreaksOnAPaidInstallment_onlyCountsFromMostRecentBackward() {
        // Most recent (highest number) is PAID, so the streak is 0 even though
        // an earlier installment was overdue — only a *consecutive*, most-recent
        // run matters, not the total count of overdue installments ever.
        List<LoanInstallment> installments = List.of(
                installment(1, InstallmentStatus.OVERDUE),
                installment(2, InstallmentStatus.PAID)
        );
        assertThat(strategy.computeScore(null, installments, List.of())).isEqualTo(100.0);
    }

    @Test
    void weight_is30() {
        assertThat(strategy.getWeight()).isEqualTo(30.0);
    }
}
