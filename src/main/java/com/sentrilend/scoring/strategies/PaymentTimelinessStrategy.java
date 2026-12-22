package com.sentrilend.scoring.strategies;

import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.scoring.ScoringStrategy;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

@Component
public class PaymentTimelinessStrategy implements ScoringStrategy {

    @Override
    public double computeScore(Loan loan, List<LoanInstallment> installments, List<Repayment> repayments) {
        LocalDate today = LocalDate.now();
        List<LoanInstallment> dueInstallments = installments.stream()
                .filter(i -> i.getDueDate().isBefore(today))
                .toList();

        if (dueInstallments.isEmpty()) return 100.0;

        long paidOnTime = dueInstallments.stream()
                .filter(i -> i.getStatus() == InstallmentStatus.PAID
                        && i.getRepayments() != null
                        && !i.getRepayments().isEmpty()
                        && i.getRepayments().stream().allMatch(r -> r.getDaysLate() == 0))
                .count();

        return (double) paidOnTime / dueInstallments.size() * 100.0;
    }

    @Override
    public double getWeight() { return 35.0; }

    @Override
    public String getName() { return "PaymentTimeliness"; }
}
