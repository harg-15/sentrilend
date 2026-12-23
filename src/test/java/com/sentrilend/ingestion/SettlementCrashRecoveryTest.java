package com.sentrilend.ingestion;

import com.sentrilend.PostgresTest;
import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.dto.response.SettlementBatchResponse;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.enums.SettlementBatchStatus;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.repository.RepaymentRepository;
import com.sentrilend.repository.SettlementBatchRepository;
import com.sentrilend.service.RepaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/** Uploads end to end on real Postgres, including dying halfway through. */
@EnabledIfDockerAvailable
class SettlementCrashRecoveryTest extends PostgresTest {

    @Autowired private SettlementIngestionService service;
    @Autowired private SettlementRecoveryScheduler recovery;
    @Autowired private SettlementBatchRepository batches;
    @Autowired private LoanInstallmentRepository installments;
    @Autowired private RepaymentRepository repayments;
    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private RepaymentService repaymentService;

    private List<LoanInstallment> unpaid;
    private final String run = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void findUnpaidInstallments() {
        unpaid = installments.findAll().stream()
                .filter(i -> i.getStatus() == InstallmentStatus.PENDING).limit(60).toList();
        assertThat(unpaid).hasSize(60);
    }

    private String line(String ref, LoanInstallment i, BigDecimal amount) {
        return "%s-%s,%d,%s,%s".formatted(run, ref, i.getId(), amount, LocalDate.now());
    }

    private String fullPayments(int count) {
        return IntStream.range(0, count)
                .mapToObj(n -> line("t" + n, unpaid.get(n), unpaid.get(n).getTotalAmount()))
                .collect(Collectors.joining("\n"));
    }

    private SettlementBatchResponse submit(String csv) {
        return service.submitBatch("test.csv", new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), "tester");
    }

    private SettlementBatchResponse awaitFinished(Long id) {
        await().atMost(java.time.Duration.ofSeconds(30))
                .until(() -> batches.findById(id).orElseThrow().getCompletedAt() != null);
        return service.getBatch(id);
    }

    private long paymentsFromThisRun() {
        return jdbc.queryForObject(
                "SELECT count(*) FROM repayments WHERE external_reference_id LIKE ?", Long.class, run + "-%");
    }

    @Test
    void mixedFile_countsNewDuplicateAndBadRowsExactly() {
        String good = fullPayments(10);
        String csv = "externalTransactionId,installmentId,amountPaid,paymentDate\n" + good + "\n"
                + good.lines().findFirst().orElseThrow() + "\n"  // same payment twice in one file
                + run + "-bad,not-a-number,10,2026-01-01\n"
                + run + "-gone,999999999,10,2026-01-01";

        SettlementBatchResponse accepted = submit(csv);
        assertThat(accepted.getStatus()).isEqualTo(SettlementBatchStatus.RECEIVED);
        SettlementBatchResponse done = awaitFinished(accepted.getId());

        assertThat(done.getStatus()).isEqualTo(SettlementBatchStatus.COMPLETED_WITH_ERRORS);
        assertThat(done.getProcessedCount()).isEqualTo(10);
        assertThat(done.getDuplicateCount()).isEqualTo(1);
        assertThat(done.getFailedCount()).isEqualTo(2);
        assertThat(service.getFailures(done.getId())).extracting("rowNumber").containsExactly(13, 14);
        assertThat(paymentsFromThisRun()).isEqualTo(10);
    }

    @Test
    void workerDyingHalfway_isResumedAndEveryPaymentIsRecordedExactlyOnce() {
        // From the 21st payment on, every call dies as if the app had been killed.
        AtomicInteger calls = new AtomicInteger();
        doAnswer(inv -> {
            if (calls.incrementAndGet() > 20) {
                throw new TransientDataAccessResourceException("simulated crash");
            }
            return inv.callRealMethod();
        }).when(repaymentService).recordRepaymentIdempotent(any(), any());

        Long id = submit(fullPayments(60)).getId();
        await().until(() -> calls.get() >= 60);
        await().until(() -> service.getBatch(id).getProcessedCount() == 20);

        assertThat(paymentsFromThisRun()).isEqualTo(20);
        assertThat(service.getBatch(id).getStatus()).isEqualTo(SettlementBatchStatus.PROCESSING);

        org.mockito.Mockito.reset(repaymentService);

        // The dead worker's lease still stands, so nobody may touch it yet.
        recovery.resumeUnfinishedBatches();
        assertThat(paymentsFromThisRun()).isEqualTo(20);

        jdbc.update("UPDATE settlement_batches SET lease_until = ? WHERE id = ?",
                LocalDateTime.now().minusSeconds(1), id);
        recovery.resumeUnfinishedBatches();
        SettlementBatchResponse done = awaitFinished(id);

        assertThat(done.getStatus()).isEqualTo(SettlementBatchStatus.COMPLETED);
        assertThat(done.getProcessedCount()).isEqualTo(60);
        assertThat(done.getDuplicateCount()).isZero();
        assertThat(paymentsFromThisRun()).isEqualTo(60);
    }

    @Test
    void severalWorkersClaimingOneBatch_onlyOneWins() {
        Long id = jdbc.queryForObject("""
                INSERT INTO settlement_batches (source_file_name, total_records) VALUES ('race.csv', 0) RETURNING id""",
                Long.class);
        int wins = IntStream.range(0, 8)
                .mapToObj(n -> CompletableFuture.supplyAsync(() -> batches.claim(id, "worker-" + n, 60)))
                .toList().stream().mapToInt(CompletableFuture::join).sum();
        jdbc.update("DELETE FROM settlement_batches WHERE id = ?", id);

        assertThat(wins).isEqualTo(1);
    }

    @Test
    void partPaymentsArrivingTogether_addUpToAPaidInstallment() {
        LoanInstallment target = unpaid.get(0);
        BigDecimal part = target.getTotalAmount().divide(BigDecimal.TEN, 2, RoundingMode.DOWN);
        BigDecimal lastPart = target.getTotalAmount().subtract(part.multiply(BigDecimal.valueOf(9)));
        String csv = IntStream.range(0, 10).mapToObj(n -> line("part" + n, target, n == 9 ? lastPart : part))
                .collect(Collectors.joining("\n"));

        awaitFinished(submit(csv).getId());

        assertThat(repayments.sumAmountPaidByInstallment(target.getId())).isEqualByComparingTo(target.getTotalAmount());
        assertThat(installments.findById(target.getId()).orElseThrow().getStatus()).isEqualTo(InstallmentStatus.PAID);
    }

    @Test
    void rowThatNeverSucceeds_isGivenUpAfterFiveTries_soTheBatchCanFinish() {
        doAnswer(inv -> {
            RepaymentRequest request = inv.getArgument(0);
            if (request.getInstallmentId().equals(unpaid.get(0).getId())) {
                throw new TransientDataAccessResourceException("simulated: always fails for this row");
            }
            return inv.callRealMethod();
        }).when(repaymentService).recordRepaymentIdempotent(any(), any());

        Long id = submit(fullPayments(3)).getId();
        for (int tries = 1; tries < 5; tries++) {
            int soFar = tries;
            await().until(() -> jdbc.queryForObject(
                    "SELECT max(attempts) FROM settlement_batch_rows WHERE batch_id = ?", Integer.class, id) == soFar);
            assertThat(service.getBatch(id).getStatus()).isEqualTo(SettlementBatchStatus.PROCESSING);
            // Let the lease run out, then try until the previous run has let go of the batch.
            jdbc.update("UPDATE settlement_batches SET lease_until = '2000-01-01' WHERE id = ?", id);
            await().until(() -> {
                recovery.resumeUnfinishedBatches();
                return jdbc.queryForObject("SELECT max(attempts) FROM settlement_batch_rows WHERE batch_id = ?",
                        Integer.class, id) > soFar;
            });
        }
        // The fifth run gave the row up; one more finds nothing left to do and closes the batch.
        jdbc.update("UPDATE settlement_batches SET lease_until = '2000-01-01' WHERE id = ?", id);
        await().until(() -> {
            recovery.resumeUnfinishedBatches();
            return batches.findById(id).orElseThrow().getCompletedAt() != null;
        });

        SettlementBatchResponse done = service.getBatch(id);
        assertThat(done.getStatus()).isEqualTo(SettlementBatchStatus.COMPLETED_WITH_ERRORS);
        assertThat(done.getProcessedCount()).isEqualTo(2);
        assertThat(done.getFailedCount()).isEqualTo(1);
        assertThat(service.getFailures(id).get(0).errorMessage()).contains("after 5 tries");
    }

    @Test
    void sameReferenceWithAnotherAmount_isReportedAndNotCountedAsARepeat() {
        LoanInstallment target = unpaid.get(0);
        awaitFinished(submit(line("same", target, new BigDecimal("100.00"))).getId());

        SettlementBatchResponse second = awaitFinished(submit(line("same", target, new BigDecimal("250.00"))).getId());

        assertThat(second.getDuplicateCount()).isZero();
        assertThat(second.getFailedCount()).isEqualTo(1);
        assertThat(service.getFailures(second.getId()).get(0).errorMessage())
                .contains("already recorded with 100.00, not 250.00");
        assertThat(repayments.sumAmountPaidByInstallment(target.getId())).isEqualByComparingTo("100.00");
    }
}
