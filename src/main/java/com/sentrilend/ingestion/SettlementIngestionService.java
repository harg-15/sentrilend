package com.sentrilend.ingestion;

import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.dto.response.SettlementBatchResponse;
import com.sentrilend.entity.SettlementBatch;
import com.sentrilend.entity.SettlementRecordFailure;
import com.sentrilend.enums.SettlementBatchStatus;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.RepaymentRepository;
import com.sentrilend.repository.SettlementBatchRepository;
import com.sentrilend.repository.SettlementRecordFailureRepository;
import com.sentrilend.service.RepaymentService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bulk settlement ingestion: parses a CSV of repayment events and processes
 * every row concurrently through
 * {@link RepaymentService#recordRepaymentIdempotent}, so a duplicate row
 * (the same event appearing twice in a file, or across two uploads) is
 * handled safely rather than double-counted. A single row failing (bad
 * data, unknown installment) does not fail the batch — it's recorded as a
 * {@link SettlementRecordFailure} and processing continues.
 * <p>
 * Rows are submitted to a virtual-thread-per-task executor
 * ({@link com.sentrilend.config.IngestionExecutorConfig}) and awaited via
 * {@link CompletableFuture}. {@link #dbConcurrencyLimiter} bounds how many
 * rows are doing database work at once, independent of how many virtual
 * threads are spawned — without it, a large batch can submit far more
 * concurrent JDBC calls than the connection pool can serve, and most of
 * them simply queue for a connection instead of making progress.
 */
@Service
@Slf4j
public class SettlementIngestionService {

    private final SettlementBatchRepository batchRepository;
    private final SettlementRecordFailureRepository failureRepository;
    private final RepaymentRepository repaymentRepository;
    private final RepaymentService repaymentService;
    private final CsvSettlementParser parser;
    private final ExecutorService settlementIngestionExecutor;

    @Value("${settlement.ingestion.max-concurrent-db-calls:15}")
    private int maxConcurrentDbCalls;

    private Semaphore dbConcurrencyLimiter;

    public SettlementIngestionService(SettlementBatchRepository batchRepository,
                                       SettlementRecordFailureRepository failureRepository,
                                       RepaymentRepository repaymentRepository,
                                       RepaymentService repaymentService,
                                       CsvSettlementParser parser,
                                       ExecutorService settlementIngestionExecutor) {
        this.batchRepository = batchRepository;
        this.failureRepository = failureRepository;
        this.repaymentRepository = repaymentRepository;
        this.repaymentService = repaymentService;
        this.parser = parser;
        this.settlementIngestionExecutor = settlementIngestionExecutor;
    }

    @PostConstruct
    void initConcurrencyLimiter() {
        this.dbConcurrencyLimiter = new Semaphore(maxConcurrentDbCalls);
    }

    public SettlementBatchResponse ingestBatch(String sourceFileName, InputStream fileStream, String createdBy) {
        List<String> lines = readLines(fileStream);
        int startIndex = (!lines.isEmpty() && parser.isHeaderLine(lines.get(0))) ? 1 : 0;
        List<String> dataLines = lines.subList(startIndex, lines.size());

        SettlementBatch batch = SettlementBatch.builder()
                .sourceFileName(sourceFileName)
                .status(SettlementBatchStatus.PROCESSING)
                .totalRecords(dataLines.size())
                .createdBy(createdBy)
                .build();
        batchRepository.save(batch);

        AtomicInteger newlyProcessed = new AtomicInteger();
        AtomicInteger duplicates = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();

        List<CompletableFuture<Void>> futures = new ArrayList<>(dataLines.size());
        for (int i = 0; i < dataLines.size(); i++) {
            int rowNumber = startIndex + i + 1; // 1-based, matches the file's real line numbers
            String line = dataLines.get(i);
            futures.add(CompletableFuture.runAsync(
                    () -> processRow(batch.getId(), rowNumber, line, newlyProcessed, duplicates, failed),
                    settlementIngestionExecutor));
        }
        futures.forEach(CompletableFuture::join);

        batch.setProcessedCount(newlyProcessed.get());
        batch.setDuplicateCount(duplicates.get());
        batch.setFailedCount(failed.get());
        batch.setStatus(failed.get() > 0 ? SettlementBatchStatus.COMPLETED_WITH_ERRORS : SettlementBatchStatus.COMPLETED);
        batch.setCompletedAt(LocalDateTime.now());
        batchRepository.save(batch);

        log.info("Settlement batch {} complete: {} total, {} processed, {} duplicate, {} failed",
                batch.getId(), batch.getTotalRecords(), newlyProcessed.get(), duplicates.get(), failed.get());

        return mapToResponse(batch);
    }

    public SettlementBatchResponse getBatch(Long id) {
        SettlementBatch batch = batchRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Settlement batch not found: " + id));
        return mapToResponse(batch);
    }

    /**
     * {@code alreadySeen} is a pre-check read taken before the idempotent
     * insert runs, so the processed/duplicate counts below are a
     * best-effort classification, not a correctness mechanism: if the same
     * external reference appears twice within one batch and both rows are
     * processed concurrently, both pre-checks can race and see "not yet
     * present," in which case both get counted as processed rather than one
     * processed and one duplicate. The database itself is never affected —
     * {@code recordRepaymentIdempotent} still resolves the race to a single
     * row — only this batch-level reporting can be off by one in that
     * narrow case. Duplicates across separate uploads are unaffected.
     */
    private void processRow(Long batchId, int rowNumber, String line,
                             AtomicInteger newlyProcessed, AtomicInteger duplicates, AtomicInteger failed) {
        dbConcurrencyLimiter.acquireUninterruptibly();
        try {
            SettlementRow row = parser.parseLine(line);

            boolean alreadySeen = repaymentRepository
                    .findByInstallmentIdAndExternalReferenceId(row.installmentId(), row.externalTransactionId())
                    .isPresent();

            RepaymentRequest request = new RepaymentRequest();
            request.setInstallmentId(row.installmentId());
            request.setAmountPaid(row.amountPaid());
            request.setPaymentDate(row.paymentDate());
            request.setExternalReferenceId(row.externalTransactionId());

            repaymentService.recordRepaymentIdempotent(request);

            if (alreadySeen) {
                duplicates.incrementAndGet();
            } else {
                newlyProcessed.incrementAndGet();
            }
        } catch (Exception e) {
            failed.incrementAndGet();
            SettlementRecordFailure failure = SettlementRecordFailure.builder()
                    .batch(batchRepository.getReferenceById(batchId))
                    .rowNumber(rowNumber)
                    .rawLine(line)
                    .errorMessage(e.getMessage())
                    .build();
            failureRepository.save(failure);
            log.warn("Settlement batch {} row {} failed: {}", batchId, rowNumber, e.getMessage());
        } finally {
            dbConcurrencyLimiter.release();
        }
    }

    private List<String> readLines(InputStream fileStream) {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(fileStream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    lines.add(line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read settlement file", e);
        }
        return lines;
    }

    private SettlementBatchResponse mapToResponse(SettlementBatch b) {
        return SettlementBatchResponse.builder()
                .id(b.getId())
                .sourceFileName(b.getSourceFileName())
                .status(b.getStatus())
                .totalRecords(b.getTotalRecords())
                .processedCount(b.getProcessedCount())
                .duplicateCount(b.getDuplicateCount())
                .failedCount(b.getFailedCount())
                .createdAt(b.getCreatedAt())
                .completedAt(b.getCompletedAt())
                .build();
    }
}
