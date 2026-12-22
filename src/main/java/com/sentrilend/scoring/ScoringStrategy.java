package com.sentrilend.scoring;

import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import java.util.List;

/**
 * One rule of the health score. An installment counts from the day after its
 * due date, the same day the nightly job marks it overdue: until then the
 * borrower still has time to pay.
 */
public interface ScoringStrategy {
    double computeScore(Loan loan, List<LoanInstallment> installments, List<Repayment> repayments);
    double getWeight();
    String getName();
}
