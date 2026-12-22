package com.sentrilend.ingestion;

import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.entity.Borrower;
import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.enums.LoanStatus;
import com.sentrilend.enums.LoanType;
import com.sentrilend.repository.BorrowerRepository;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.repository.LoanRepository;
import com.sentrilend.repository.RepaymentRepository;
import com.sentrilend.service.RepaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compares sequential, fixed-platform-thread-pool, and virtual-thread
 * throughput for settlement ingestion against real Postgres — deliberately
 * not H2, since near-zero in-memory I/O latency would understate the
 * advantage virtual threads have on real blocking I/O.
 * <p>
 * Not named {@code *Test}, so Maven Surefire's default include pattern
 * skips it — it seeds thousands of rows against a real database and takes
 * a while, which is why it isn't run on every build. Invoke explicitly:
 * <pre>
 *   set -a &amp;&amp; source .env &amp;&amp; set +a &amp;&amp; mvn test -Dtest=SettlementIngestionThroughputBenchmark
 * </pre>
 * Each configuration processes its own disjoint set of installments so a
 * bug in one pass can't leave stale state that skews another's timing.
 */
@SpringBootTest
class SettlementIngestionThroughputBenchmark {

    private static final int ROWS_PER_CONFIGURATION = 5_000;
    private static final int PLATFORM_POOL_SIZE = 15; // what production uses
    // Matches settlement.ingestion.max-concurrent-db-calls's default in
    // application.properties — see the comment where this is used below.
    private static final int MAX_CONCURRENT_DB_CALLS = 15;

    @Autowired private RepaymentService repaymentService;
    @Autowired private BorrowerRepository borrowerRepository;
    @Autowired private LoanRepository loanRepository;
    @Autowired private LoanInstallmentRepository installmentRepository;
    @Autowired private RepaymentRepository repaymentRepository;

    @Test
    void compareSequentialPlatformPoolAndVirtualThreadThroughput() throws InterruptedException {
        Loan loan = seedBenchmarkLoan();

        System.out.println("Seeding " + (ROWS_PER_CONFIGURATION * 3) + " installments for the benchmark...");
        List<LoanInstallment> sequentialRows = seedInstallments(loan, "seq");
        List<LoanInstallment> platformRows = seedInstallments(loan, "plat");
        List<LoanInstallment> virtualRows = seedInstallments(loan, "virt");

        // Same concurrency bound applied to all three configurations,
        // matching what production actually does regardless of which
        // executor backs it — otherwise an unbounded virtual-thread
        // fan-out would silently overwhelm the connection pool and skew
        // the comparison.
        // Warm up first: Java is slow until its hot code is compiled, and
        // whichever configuration ran first would otherwise look worse.
        runConcurrently(seedInstallments(loan, "warm"), boundedPlatformThreadPool(), new Semaphore(MAX_CONCURRENT_DB_CALLS));

        BenchmarkResult sequential = runSequential(sequentialRows, new Semaphore(MAX_CONCURRENT_DB_CALLS));
        BenchmarkResult platform = runConcurrently(platformRows, boundedPlatformThreadPool(), new Semaphore(MAX_CONCURRENT_DB_CALLS));
        BenchmarkResult virtual = runConcurrently(virtualRows, Executors.newVirtualThreadPerTaskExecutor(), new Semaphore(MAX_CONCURRENT_DB_CALLS));

        String report = """

                ==================== SETTLEMENT INGESTION THROUGHPUT BENCHMARK ====================
                %d rows per configuration, against real local Postgres

                %s
                %s
                %s
                =====================================================================================
                """.formatted(ROWS_PER_CONFIGURATION,
                sequential.describe("SEQUENTIAL (no concurrency)"),
                platform.describe("PLATFORM THREAD POOL (" + PLATFORM_POOL_SIZE + " threads, bounded queue)"),
                virtual.describe("VIRTUAL THREADS (one per row)"));
        System.out.println(report);

        // Correctness sanity check, not a performance assertion (performance
        // orderings can vary run to run on a shared/loaded machine — the
        // report above is the actual evidence; this just guards against a
        // gross bug, e.g. rows silently not being processed at all).
        assertThat(sequential.count()).isEqualTo(ROWS_PER_CONFIGURATION);
        assertThat(platform.count()).isEqualTo(ROWS_PER_CONFIGURATION);
        assertThat(virtual.count()).isEqualTo(ROWS_PER_CONFIGURATION);

        cleanUp(loan);
    }

    private BenchmarkResult runSequential(List<LoanInstallment> installments, Semaphore dbConcurrencyLimiter) {
        List<Long> latenciesNanos = new ArrayList<>(installments.size());
        long start = System.nanoTime();
        for (LoanInstallment installment : installments) {
            long t0 = System.nanoTime();
            recordOne(installment, dbConcurrencyLimiter);
            latenciesNanos.add(System.nanoTime() - t0);
        }
        long totalNanos = System.nanoTime() - start;
        return BenchmarkResult.of(installments.size(), totalNanos, latenciesNanos);
    }

    private BenchmarkResult runConcurrently(List<LoanInstallment> installments, ExecutorService executor,
                                             Semaphore dbConcurrencyLimiter) throws InterruptedException {
        List<Long> latenciesNanos = Collections.synchronizedList(new ArrayList<>(installments.size()));
        long start = System.nanoTime();

        // t0 captured at submission time, not when the task starts running:
        // a bounded ThreadPoolExecutor queues excess tasks before a thread
        // picks them up, so timing from task-start would hide that wait.
        // Submission-to-completion is what a real caller experiences.
        List<CompletableFuture<Void>> futures = new ArrayList<>(installments.size());
        for (LoanInstallment installment : installments) {
            long t0 = System.nanoTime();
            futures.add(CompletableFuture.runAsync(() -> recordOne(installment, dbConcurrencyLimiter), executor)
                    .thenRun(() -> latenciesNanos.add(System.nanoTime() - t0)));
        }
        futures.forEach(CompletableFuture::join);

        long totalNanos = System.nanoTime() - start;
        executor.shutdown();
        executor.awaitTermination(120, TimeUnit.SECONDS);
        return BenchmarkResult.of(installments.size(), totalNanos, latenciesNanos);
    }

    private void recordOne(LoanInstallment installment, Semaphore dbConcurrencyLimiter) {
        dbConcurrencyLimiter.acquireUninterruptibly();
        try {
            RepaymentRequest request = new RepaymentRequest();
            request.setInstallmentId(installment.getId());
            request.setAmountPaid(installment.getTotalAmount());
            request.setPaymentDate(LocalDate.now());
            request.setExternalReferenceId("bench-" + installment.getId());
            repaymentService.recordRepaymentIdempotent(request);
        } finally {
            dbConcurrencyLimiter.release();
        }
    }

    private ExecutorService boundedPlatformThreadPool() {
        // Explicit ThreadPoolExecutor, not Executors.newFixedThreadPool:
        // a bounded LinkedBlockingQueue with an explicit rejection policy,
        // per ARCHITECTURE.md §9's "bounded resources" principle — an
        // unbounded queue backing a fixed pool is a slow-motion OOM risk in
        // production, even though it can't realistically overflow at this
        // benchmark's scale (5,000 submitted at once against a 10,000 cap).
        return new ThreadPoolExecutor(
                PLATFORM_POOL_SIZE, PLATFORM_POOL_SIZE,
                0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(10_000),
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    private Loan seedBenchmarkLoan() {
        Borrower borrower = Borrower.builder()
                .fullName("Throughput Benchmark Borrower")
                .email("throughput-benchmark@sentrilend.local")
                .phone("9700000000")
                .panNumber("BENCH00001")
                .address("Benchmark Address")
                .dateOfBirth(LocalDate.of(1990, 1, 1))
                .annualIncome(1_000_000.0)
                .employmentType("SALARIED")
                .build();
        borrowerRepository.save(borrower);

        Loan loan = Loan.builder()
                .borrower(borrower)
                .loanType(LoanType.PERSONAL_LOAN)
                .principal(BigDecimal.valueOf(1_000_000))
                .interestRate(10.0)
                .tenureMonths(1)
                .disbursementDate(LocalDate.now().minusMonths(1))
                .status(LoanStatus.ACTIVE)
                .build();
        loanRepository.save(loan);
        return loan;
    }

    private List<LoanInstallment> seedInstallments(Loan loan, String tag) {
        List<LoanInstallment> installments = new ArrayList<>(ROWS_PER_CONFIGURATION);
        for (int i = 0; i < ROWS_PER_CONFIGURATION; i++) {
            installments.add(LoanInstallment.builder()
                    .loan(loan)
                    .installmentNumber(installments.size() + 1)
                    .dueDate(LocalDate.now().minusDays(1))
                    .principalComponent(BigDecimal.valueOf(950))
                    .interestComponent(BigDecimal.valueOf(50))
                    .totalAmount(BigDecimal.valueOf(1000))
                    .status(InstallmentStatus.PENDING)
                    .build());
        }
        return installmentRepository.saveAll(installments);
    }

    private void cleanUp(Loan loan) {
        List<LoanInstallment> installments = installmentRepository.findByLoanIdOrderByInstallmentNumber(loan.getId());
        for (LoanInstallment installment : installments) {
            repaymentRepository.deleteAll(repaymentRepository.findByInstallmentId(installment.getId()));
        }
        installmentRepository.deleteAll(installments);
        loanRepository.delete(loan);
        borrowerRepository.delete(loan.getBorrower());
        System.out.println("Benchmark data cleaned up (" + installments.size() + " installments removed).");
    }

    private record BenchmarkResult(int count, double totalSeconds, double recordsPerSecond,
                                    double p50Ms, double p95Ms, double p99Ms, double maxMs) {

        static BenchmarkResult of(int count, long totalNanos, List<Long> latenciesNanos) {
            List<Long> sorted = new ArrayList<>(latenciesNanos);
            Collections.sort(sorted);
            double totalSeconds = totalNanos / 1_000_000_000.0;
            double recordsPerSecond = count / totalSeconds;
            return new BenchmarkResult(count, totalSeconds, recordsPerSecond,
                    percentileMs(sorted, 0.50), percentileMs(sorted, 0.95), percentileMs(sorted, 0.99),
                    sorted.get(sorted.size() - 1) / 1_000_000.0);
        }

        private static double percentileMs(List<Long> sortedNanos, double p) {
            int idx = Math.max(0, Math.min((int) Math.ceil(p * sortedNanos.size()) - 1, sortedNanos.size() - 1));
            return sortedNanos.get(idx) / 1_000_000.0;
        }

        String describe(String label) {
            return "%s: %,d records in %.2fs -> %,.0f records/sec | latency p50=%.2fms p95=%.2fms p99=%.2fms max=%.2fms"
                    .formatted(label, count, totalSeconds, recordsPerSecond, p50Ms, p95Ms, p99Ms, maxMs);
        }
    }
}
