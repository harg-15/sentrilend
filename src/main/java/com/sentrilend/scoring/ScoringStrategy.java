package com.sentrilend.scoring;

import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import java.util.List;

public interface ScoringStrategy {
    double computeScore(Loan loan, List<LoanInstallment> installments, List<Repayment> repayments);
    double getWeight();
    String getName();
}
