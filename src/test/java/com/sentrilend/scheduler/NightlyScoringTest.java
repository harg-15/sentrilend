package com.sentrilend.scheduler;

import com.sentrilend.PostgresTest;
import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.entity.Loan;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.scoring.ScoringEngine;
import com.sentrilend.service.LoanService;
import com.sentrilend.service.RepaymentService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/** The nightly job against real Postgres: payments arriving during it, failures, and query counts. */
@EnabledIfDockerAvailable
class NightlyScoringTest extends PostgresTest {

    @Autowired private ScoringScheduler scheduler;
    @Autowired private RepaymentService repaymentService;
    @Autowired private LoanInstallmentRepository installments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private LoanService loanService;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @MockitoSpyBean private ScoringEngine scoringEngine;

    @BeforeEach
    void letTheJobRunAgain() {
        // The demo data already ran the job once, and ShedLock blocks a second run so soon.
        jdbc.update("UPDATE shedlock SET lock_until = '2000-01-01' WHERE name = 'scoringJob'");
    }

    /**
     * The job used to read "PENDING", wait for the payment to finish, and then
     * write "OVERDUE" over the "PAID" it had just missed.
     */
    @Test
    void paymentCommittedWhileTheJobWaits_staysPaid() {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM loan_installments WHERE status = 'PENDING' ORDER BY id DESC LIMIT 2", Long.class);
        Long beingPaid = ids.get(0);
        Long unpaid = ids.get(1);
        jdbc.update("UPDATE loan_installments SET due_date = ? WHERE id IN (?, ?)",
                LocalDate.now().minusDays(1), beingPaid, unpaid);

        CompletableFuture<Void> job = new TransactionTemplate(transactionManager).execute(status -> {
            repaymentService.recordRepayment(fullPayment(beingPaid)); // holds the row's lock until commit
            CompletableFuture<Void> running = CompletableFuture.runAsync(scheduler::runNightlyScoring);
            await().atMost(Duration.ofSeconds(20)).until(this::someoneIsWaitingForALock);
            return running;
        });
        job.orTimeout(30, TimeUnit.SECONDS).join();

        assertThat(statusOf(beingPaid)).isEqualTo(InstallmentStatus.PAID);
        assertThat(statusOf(unpaid)).isEqualTo(InstallmentStatus.OVERDUE);
    }

    @Test
    void oneLoanThatCannotBeScored_doesNotStopTheOthers() {
        List<Long> loans = jdbc.queryForList("SELECT id FROM loans WHERE status = 'ACTIVE' ORDER BY id LIMIT 3", Long.class);
        jdbc.update("UPDATE loans SET health_score = 1 WHERE id IN (?, ?, ?)", loans.toArray());
        doAnswer(inv -> {
            if (inv.<Loan>getArgument(0).getId().equals(loans.get(1))) {
                throw new IllegalStateException("simulated");
            }
            return inv.callRealMethod();
        }).when(scoringEngine).computeHealthScore(any(), any(), any());

        scheduler.runNightlyScoring();

        assertThat(scoreOf(loans.get(0))).isNotEqualTo(1);
        assertThat(scoreOf(loans.get(1))).isEqualTo(1);
        assertThat(scoreOf(loans.get(2))).isNotEqualTo(1);
    }

    @Test
    void listsAndTheJobDoNotRunOneQueryPerRow() {
        Long loan = jdbc.queryForObject("SELECT min(id) FROM loans WHERE tenure_months = 60", Long.class);
        int active = jdbc.queryForObject("SELECT count(*) FROM loans WHERE status = 'ACTIVE'", Integer.class);

        assertThat(queriesFor(() -> loanService.getLoansWithFilters(null, null, null, null, PageRequest.of(0, 100))))
                .isLessThanOrEqualTo(3);
        assertThat(queriesFor(() -> loanService.getLoanInstallments(loan))).isLessThanOrEqualTo(3);
        // Two reads and at most two writes (score, alert) for each loan.
        assertThat(queriesFor(scheduler::runNightlyScoring)).isLessThanOrEqualTo(2 + active * 4L);
    }

    private long queriesFor(Runnable work) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        work.run();
        statistics.setStatisticsEnabled(false);
        return statistics.getPrepareStatementCount();
    }

    private int scoreOf(Long loanId) {
        return jdbc.queryForObject("SELECT health_score FROM loans WHERE id = ?", Integer.class, loanId);
    }

    private RepaymentRequest fullPayment(Long installmentId) {
        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(installmentId);
        request.setAmountPaid(installments.findById(installmentId).orElseThrow().getTotalAmount());
        request.setPaymentDate(LocalDate.now());
        return request;
    }

    private boolean someoneIsWaitingForALock() {
        return jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Long.class) > 0;
    }

    private InstallmentStatus statusOf(Long id) {
        return installments.findById(id).orElseThrow().getStatus();
    }
}
