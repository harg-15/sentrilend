package com.sentrilend.scheduler;

import com.sentrilend.entity.PortfolioSnapshot;
import com.sentrilend.enums.LoanType;
import com.sentrilend.enums.RiskTier;
import com.sentrilend.repository.LoanRepository;
import com.sentrilend.repository.PortfolioSnapshotRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

@Component
@RequiredArgsConstructor
@Slf4j
public class PortfolioSnapshotScheduler {

    private final LoanRepository loanRepository;
    private final PortfolioSnapshotRepository snapshotRepository;

    @Scheduled(cron = "0 30 1 * * *")
    @SchedulerLock(name = "portfolioSnapshotJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    @Transactional
    // Evicts both PortfolioService cache entries ("latest" and "last30")
    // so the next read reflects today's new snapshot instead of serving
    // yesterday's cached one. Harmless no-op if this run skips (snapshot
    // already existed) — an unnecessary evict just means one extra DB read
    // on the next request, not a correctness issue.
    @CacheEvict(cacheNames = "portfolio-snapshot", allEntries = true)
    public void takePortfolioSnapshot() {
        LocalDate today = LocalDate.now();
        if (snapshotRepository.existsBySnapshotDate(today)) {
            log.info("Portfolio snapshot for {} already exists, skipping", today);
            return;
        }

        log.info("Taking portfolio snapshot for {}", today);

        long totalActive = loanRepository.countActiveLoans();
        long standardCount = loanRepository.countByRiskTierAndStatusActive(RiskTier.STANDARD);
        long watchCount    = loanRepository.countByRiskTierAndStatusActive(RiskTier.WATCH);
        long stressCount   = loanRepository.countByRiskTierAndStatusActive(RiskTier.STRESS);
        long npaCount      = loanRepository.countByRiskTierAndStatusActive(RiskTier.NPA);

        double npaRate = totalActive > 0 ? (double) npaCount / totalActive * 100.0 : 0.0;
        Double avgScore = loanRepository.avgHealthScore();

        BigDecimal homeExp     = loanRepository.sumPrincipalByLoanType(LoanType.HOME_LOAN);
        BigDecimal personalExp = loanRepository.sumPrincipalByLoanType(LoanType.PERSONAL_LOAN);
        BigDecimal vehicleExp  = loanRepository.sumPrincipalByLoanType(LoanType.VEHICLE_LOAN);
        BigDecimal totalExp    = loanRepository.sumTotalActivePrincipal();

        PortfolioSnapshot snapshot = PortfolioSnapshot.builder()
                .snapshotDate(today)
                .totalActiveLoans(totalActive)
                .npaLoans(npaCount)
                .npaRate(npaRate)
                .avgHealthScore(avgScore != null ? avgScore : 0.0)
                .totalExposure(totalExp)
                .homeLoansExposure(homeExp)
                .personalLoansExposure(personalExp)
                .vehicleLoansExposure(vehicleExp)
                .standardCount(standardCount)
                .watchCount(watchCount)
                .stressCount(stressCount)
                .npaCount(npaCount)
                .build();

        snapshotRepository.save(snapshot);
        log.info("Portfolio snapshot saved: total={}, NPA rate={}%", totalActive, String.format("%.2f", npaRate));
    }
}
