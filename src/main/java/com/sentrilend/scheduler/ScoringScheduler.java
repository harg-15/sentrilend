package com.sentrilend.scheduler;

import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import com.sentrilend.entity.RiskAlert;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.enums.LoanStatus;
import com.sentrilend.enums.RiskTier;
import com.sentrilend.repository.*;
import com.sentrilend.scoring.ScoringEngine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class ScoringScheduler {

    private final LoanRepository loanRepository;
    private final LoanInstallmentRepository installmentRepository;
    private final RiskAlertRepository riskAlertRepository;
    private final ScoringEngine scoringEngine;
    private final PlatformTransactionManager transactionManager;

    /**
     * Deliberately not one big transaction. Marking overdue installments is a
     * single short UPDATE, so payments never wait for the scoring, and each
     * loan is scored in its own transaction, so one failure undoes only that
     * loan and not the whole night's work.
     */
    @Scheduled(cron = "0 0 1 * * *")
    @SchedulerLock(name = "scoringJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void runNightlyScoring() {
        int overdue = installmentRepository.markOverdue(LocalDate.now());
        List<Long> loanIds = loanRepository.findActiveIds();
        log.info("Nightly scoring: {} installments newly overdue, {} loans to score", overdue, loanIds.size());

        TransactionTemplate perLoan = new TransactionTemplate(transactionManager);
        int failed = 0;
        for (Long loanId : loanIds) {
            try {
                perLoan.executeWithoutResult(status -> score(loanId));
            } catch (Exception e) {
                failed++;
                log.error("Could not score loan {}", loanId, e);
            }
        }
        log.info("Nightly scoring complete: {} scored, {} failed", loanIds.size() - failed, failed);
    }

    private void score(Long loanId) {
        Loan loan = loanRepository.findById(loanId).orElseThrow();
        List<LoanInstallment> installments = installmentRepository.findWithRepayments(loanId);
        List<Repayment> repayments = installments.stream().flatMap(i -> i.getRepayments().stream()).toList();

        int newScore = scoringEngine.computeHealthScore(loan, installments, repayments);
        RiskTier newTier = scoringEngine.classifyRiskTier(newScore);
        RiskTier previousTier = loan.getRiskTier();

        // The loan is managed by this transaction, so changes are saved at commit.
        loan.setHealthScore(newScore);
        loan.setRiskTier(newTier);
        if (installments.stream().allMatch(i -> i.getStatus() == InstallmentStatus.PAID)) {
            loan.setStatus(LoanStatus.CLOSED);
        }

        if (previousTier != newTier && isDegrade(previousTier, newTier)) {
            riskAlertRepository.save(RiskAlert.builder()
                    .loan(loan)
                    .previousTier(previousTier)
                    .newTier(newTier)
                    .assignedOfficer(loan.getAssignedOfficer())
                    .build());
            log.info("Alert created for loan {}: {} -> {}", loanId, previousTier, newTier);
        }
    }

    private boolean isDegrade(RiskTier prev, RiskTier next) {
        RiskTier[] tiers = {RiskTier.STANDARD, RiskTier.WATCH, RiskTier.STRESS, RiskTier.NPA};
        int prevIdx = -1, nextIdx = -1;
        for (int i = 0; i < tiers.length; i++) {
            if (tiers[i] == prev) prevIdx = i;
            if (tiers[i] == next) nextIdx = i;
        }
        return nextIdx > prevIdx;
    }
}

