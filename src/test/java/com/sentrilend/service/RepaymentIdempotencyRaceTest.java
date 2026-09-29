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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deterministic reproduction of a duplicate-repayment race condition on the
 * unprotected {@code recordRepayment} path, against a real database rather
 * than mocks — a race is a property of concurrent transactions and
 * connections, not something a mocked repository can express.
 * <p>
 * Not annotated {@code @Transactional} at the class/method level: the two
 * background threads below each go through {@code RepaymentService}'s own
 * transactional boundary on their own connection, so wrapping the test
 * method itself in a transaction wouldn't extend to them and would also
 * roll back the seed data before the assertions run.
 */
@SpringBootTest
@ActiveProfiles("test")
class RepaymentIdempotencyRaceTest {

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
    void recordRepayment_withoutIdempotencyKey_isVulnerableToDuplicateProcessingUnderConcurrency() throws InterruptedException {
        LoanInstallment installment = seedPendingInstallment("race-manual");

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(installment.getId());
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.now());
        // No externalReferenceId — this exercises the manual-entry path,
        // which has no idempotency guarantee by design.

        runConcurrently(
                () -> repaymentService.recordRepayment(request),
                () -> repaymentService.recordRepayment(request)
        );

        List<Repayment> repayments = repaymentRepository.findByInstallmentId(installment.getId());
        // This is the bug, reproduced on demand: both threads read
        // "nothing paid yet" before either commits, so both insert. Without
        // an idempotency key, nothing prevents this on this code path.
        assertThat(repayments).hasSize(2);

        cleanUp(installment);
    }

    private void runConcurrently(Runnable a, Runnable b) throws InterruptedException {
        CountDownLatch bothReady = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        pool.submit(() -> { bothReady.countDown(); awaitUninterruptibly(go); a.run(); });
        pool.submit(() -> { bothReady.countDown(); awaitUninterruptibly(go); b.run(); });

        assertThat(bothReady.await(5, TimeUnit.SECONDS)).isTrue();
        go.countDown(); // release both threads at the same instant
        pool.shutdown();
        assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
    }

    private LoanInstallment seedPendingInstallment(String tag) {
        Borrower borrower = Borrower.builder()
                .fullName("Race Test Borrower " + tag)
                .email(tag + "@race-test.local")
                .phone("9" + Math.abs(tag.hashCode() % 1_000_000_000))
                .panNumber(("RACE" + tag).toUpperCase().substring(0, Math.min(10, ("RACE" + tag).length())))
                .address("Test Address")
                .dateOfBirth(LocalDate.of(1990, 1, 1))
                .annualIncome(500000.0)
                .employmentType("SALARIED")
                .build();
        borrowerRepository.save(borrower);

        Loan loan = Loan.builder()
                .borrower(borrower)
                .loanType(LoanType.PERSONAL_LOAN)
                .principal(BigDecimal.valueOf(10000))
                .interestRate(10.0)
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
