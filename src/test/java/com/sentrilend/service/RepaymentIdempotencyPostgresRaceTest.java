package com.sentrilend.service;

import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.entity.Borrower;
import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.enums.LoanStatus;
import com.sentrilend.enums.LoanType;
import com.sentrilend.repository.BorrowerRepository;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.repository.LoanRepository;
import com.sentrilend.repository.RepaymentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves {@code recordRepaymentIdempotent} is safe under real concurrency,
 * against Postgres rather than H2. This distinction matters: H2 does not
 * serialize two concurrent transactions against the same not-yet-committed
 * unique-index entry the way Postgres does, so a test verifying a
 * database-level guarantee has to run against the real target database to
 * mean anything. Requires Docker; skipped (not failed) via
 * {@code @EnabledIfDockerAvailable} when unavailable.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@EnabledIfDockerAvailable
class RepaymentIdempotencyPostgresRaceTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void overrideDatasourceWithRealPostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        // The rest of the suite defaults to H2; override the datasource
        // back to real Flyway-managed Postgres for this class specifically.
        // driver-class-name must be overridden explicitly too — HikariCP
        // otherwise keeps the H2 driver configured for the suite, which
        // refuses a postgresql:// URL.
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired
    private RepaymentService repaymentService;
    @Autowired
    private BorrowerRepository borrowerRepository;
    @Autowired
    private LoanRepository loanRepository;
    @Autowired
    private LoanInstallmentRepository installmentRepository;
    @Autowired
    private RepaymentRepository repaymentRepository;

    @Test
    void recordRepaymentIdempotent_sameExternalReferenceId_isSafeUnderConcurrency_onRealPostgres() throws InterruptedException {
        LoanInstallment installment = seedPendingInstallment();

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(installment.getId());
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.now());
        request.setExternalReferenceId("gateway-txn-postgres-race-001");

        runConcurrently(
                () -> repaymentService.recordRepaymentIdempotent(request),
                () -> repaymentService.recordRepaymentIdempotent(request)
        );

        List<Repayment> repayments = repaymentRepository.findByInstallmentId(installment.getId());
        // On real Postgres, the second transaction's INSERT blocks on the
        // first's uncommitted unique-index entry, then fails outright once
        // the first commits — caught by recordRepaymentIdempotent's
        // DataIntegrityViolationException handler, which returns the
        // winner's row instead of erroring. Exactly one row, always.
        assertThat(repayments).hasSize(1);

        cleanUp(installment);
    }

    private void runConcurrently(Runnable a, Runnable b) throws InterruptedException {
        CountDownLatch bothReady = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        pool.submit(() -> { bothReady.countDown(); awaitUninterruptibly(go); a.run(); });
        pool.submit(() -> { bothReady.countDown(); awaitUninterruptibly(go); b.run(); });

        assertThat(bothReady.await(5, TimeUnit.SECONDS)).isTrue();
        go.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
    }

    private LoanInstallment seedPendingInstallment() {
        Borrower borrower = Borrower.builder()
                .fullName("Postgres Race Test Borrower")
                .email("postgres-race@race-test.local")
                .phone("9123456780")
                .panNumber("PGRACE0001")
                .address("Test Address")
                .dateOfBirth(LocalDate.of(1990, 1, 1))
                .annualIncome(BigDecimal.valueOf(500000.0))
                .employmentType("SALARIED")
                .build();
        borrowerRepository.save(borrower);

        Loan loan = Loan.builder()
                .borrower(borrower)
                .loanType(LoanType.PERSONAL_LOAN)
                .principal(BigDecimal.valueOf(10000))
                .interestRate(BigDecimal.valueOf(10.0))
                .tenureMonths(1)
                .disbursementDate(LocalDate.now().minusMonths(1))
                .status(LoanStatus.ACTIVE)
                .build();
        loanRepository.save(loan);

        LoanInstallment installment = LoanInstallment.builder()
                .loan(loan)
                .installmentNumber(1)
                .dueDate(LocalDate.now().plusDays(5))
                .principalComponent(BigDecimal.valueOf(9500))
                .interestComponent(BigDecimal.valueOf(500))
                .totalAmount(BigDecimal.valueOf(10000))
                .status(InstallmentStatus.PENDING)
                .build();
        installmentRepository.save(installment);
        return installment;
    }

    private void cleanUp(LoanInstallment installment) {
        repaymentRepository.deleteAll(repaymentRepository.findByInstallmentId(installment.getId()));
        installmentRepository.delete(installment);
        loanRepository.delete(installment.getLoan());
        borrowerRepository.delete(installment.getLoan().getBorrower());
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
