package com.sentrilend.scheduler;

import com.sentrilend.SentriLendApplication;
import com.sentrilend.entity.Borrower;
import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.enums.LoanStatus;
import com.sentrilend.enums.LoanType;
import com.sentrilend.enums.RiskTier;
import com.sentrilend.repository.BorrowerRepository;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.repository.LoanRepository;
import com.sentrilend.repository.RiskAlertRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves {@code @SchedulerLock} prevents duplicate scheduler runs across
 * application instances. Two independent Spring contexts, sharing one
 * Testcontainers Postgres instance, stand in for two app instances behind a
 * load balancer. Both call {@code ScoringScheduler.runNightlyScoring()} at
 * the same instant via a {@link CountDownLatch}, through each context's
 * Spring-managed bean so the call is routed through the ShedLock AOP proxy
 * exactly as a real {@code @Scheduled} trigger would be.
 * <p>
 * Without the lock, both instances would independently score the same
 * degrading loan and each insert their own {@code RiskAlert}. With it, only
 * one instance's call runs the job body; the other is skipped.
 */
@Testcontainers
@EnabledIfDockerAvailable
class ScoringSchedulerLockTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    private ConfigurableApplicationContext instanceA;
    private ConfigurableApplicationContext instanceB;
    private Long seededLoanId;

    @BeforeEach
    void startBothInstancesAndSeedADegradingLoan() {
        instanceA = startInstance();
        instanceB = startInstance();
        seededLoanId = seedLoanThatWillDegradeOnScoring(instanceA);
    }

    @AfterEach
    void tearDown() {
        if (instanceA != null) instanceA.close();
        if (instanceB != null) instanceB.close();
    }

    @Test
    void concurrentSchedulerRunsAcrossTwoInstances_produceExactlyOneAlert() throws InterruptedException {
        ScoringScheduler schedulerA = instanceA.getBean(ScoringScheduler.class);
        ScoringScheduler schedulerB = instanceB.getBean(ScoringScheduler.class);

        CountDownLatch bothReady = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        Runnable runA = () -> {
            bothReady.countDown();
            awaitUninterruptibly(go);
            schedulerA.runNightlyScoring();
        };
        Runnable runB = () -> {
            bothReady.countDown();
            awaitUninterruptibly(go);
            schedulerB.runNightlyScoring();
        };

        pool.submit(runA);
        pool.submit(runB);
        assertThat(bothReady.await(5, TimeUnit.SECONDS)).isTrue();
        go.countDown(); // release both threads at the same instant
        pool.shutdown();
        assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();

        RiskAlertRepository alerts = instanceA.getBean(RiskAlertRepository.class);
        // Scoped to the specific loan this test seeded, not a whole-table
        // count: the shared Testcontainers Postgres instance can carry
        // other tier-degrading loans across runs, and a global count would
        // be a false failure unrelated to what this test actually checks.
        assertThat(alerts.findByLoanId(seededLoanId)).hasSize(1);
    }

    private ConfigurableApplicationContext startInstance() {
        Map<String, Object> props = new HashMap<>();
        props.put("spring.datasource.url", POSTGRES.getJdbcUrl());
        props.put("spring.datasource.username", POSTGRES.getUsername());
        props.put("spring.datasource.password", POSTGRES.getPassword());
        props.put("spring.datasource.driver-class-name", "org.postgresql.Driver");
        props.put("spring.main.web-application-type", "none");
        props.put("spring.main.banner-mode", "off");
        props.put("jwt.secret", "shedlock-integration-test-secret-key-not-used-for-real-auth");
        // Command-line arguments, not .properties(...): those are only
        // defaults, so application.properties would win and this test would
        // quietly use whatever Postgres is running on localhost.
        return new SpringApplicationBuilder(SentriLendApplication.class)
                .run(props.entrySet().stream()
                        .map(e -> "--" + e.getKey() + "=" + e.getValue())
                        .toArray(String[]::new));
    }

    private Long seedLoanThatWillDegradeOnScoring(ConfigurableApplicationContext ctx) {
        BorrowerRepository borrowerRepository = ctx.getBean(BorrowerRepository.class);
        LoanRepository loanRepository = ctx.getBean(LoanRepository.class);
        LoanInstallmentRepository installmentRepository = ctx.getBean(LoanInstallmentRepository.class);

        // Unique per test run, not a fixed value: this test's Postgres
        // container is shared across the two Spring contexts it starts
        // within one run, and — observed directly while writing this test —
        // container cleanup between separate `mvn test` invocations is not
        // always synchronous, so a fixed email/PAN/phone can collide with a
        // previous run's leftover row and fail on a unique constraint that
        // has nothing to do with what this test actually verifies.
        String uniqueSuffix = java.util.UUID.randomUUID().toString().substring(0, 8);
        Borrower borrower = Borrower.builder()
                .fullName("Race Condition Test Borrower")
                .email("race-test-" + uniqueSuffix + "@sentrilend.local")
                .phone("9" + Math.abs(uniqueSuffix.hashCode() % 100_000_000))
                .panNumber(("RC" + uniqueSuffix).toUpperCase().substring(0, 10))
                .address("Test")
                .dateOfBirth(LocalDate.of(1990, 1, 1))
                .annualIncome(BigDecimal.valueOf(500000.0))
                .employmentType("SALARIED")
                .build();
        borrowerRepository.save(borrower);

        // STANDARD/100 today; one overdue, unpaid installment due yesterday
        // is enough to drag the weighted score down into NPA territory
        // (see ARCHITECTURE.md §4's worked example for the formula) —
        // guaranteed to be a tier degrade, and therefore guaranteed to
        // raise exactly one RiskAlert per scheduler run that isn't skipped.
        Loan loan = Loan.builder()
                .borrower(borrower)
                .loanType(LoanType.PERSONAL_LOAN)
                .principal(BigDecimal.valueOf(1100))
                .interestRate(BigDecimal.valueOf(12.0))
                .tenureMonths(1)
                .disbursementDate(LocalDate.now().minusMonths(2))
                .status(LoanStatus.ACTIVE)
                .riskTier(RiskTier.STANDARD)
                .healthScore(100)
                .build();
        loanRepository.save(loan);

        LoanInstallment overdue = LoanInstallment.builder()
                .loan(loan)
                .installmentNumber(1)
                .dueDate(LocalDate.now().minusDays(1))
                .principalComponent(BigDecimal.valueOf(1000))
                .interestComponent(BigDecimal.valueOf(100))
                .totalAmount(BigDecimal.valueOf(1100))
                .status(InstallmentStatus.OVERDUE)
                .build();
        installmentRepository.save(overdue);
        return loan.getId();
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }
}
