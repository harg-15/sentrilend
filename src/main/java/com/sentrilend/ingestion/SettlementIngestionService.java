package com.sentrilend.ingestion;

import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.dto.response.SettlementBatchResponse;
import com.sentrilend.dto.response.SettlementRowResponse;
import com.sentrilend.entity.SettlementBatch;
import com.sentrilend.entity.SettlementBatchRow;
import com.sentrilend.enums.SettlementBatchStatus;
import com.sentrilend.enums.SettlementRowStatus;
import com.sentrilend.exception.BadRequestException;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.SettlementBatchRepository;
import com.sentrilend.repository.SettlementBatchRowRepository;
import com.sentrilend.service.RepaymentService.IdempotentResult;
import com.sentrilend.service.RepaymentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/**
 * Bulk settlement ingestion, in two steps so that a crash loses nothing.
 * <ol>
 *   <li>{@link #submitBatch} saves the batch and every row as PENDING in one
 *       transaction and returns straight away.</li>
 *   <li>{@link #processBatch} works through the PENDING rows in the
 *       background, many at a time. Each row's outcome is saved as it
 *       happens; a bad row is marked FAILED and the rest carry on.</li>
 * </ol>
 * If the app dies during step 2, {@link SettlementRecoveryScheduler} calls
 * {@code processBatch} again and it continues from the rows still PENDING.
 * <p>
 * The row executor has a fixed number of threads, fewer than the connection
 * pool has connections, so a large file can't starve the rest of the app of
 * database access (see config/IngestionExecutorConfig).
 */
@Service
@Slf4j
public class SettlementIngestionService {

    private static final int MAX_ATTEMPTS = 5;

    private final SettlementBatchRepository batchRepository;
    private final SettlementBatchRowRepository rowRepository;
    private final RepaymentService repaymentService;
    private final CsvSettlementParser parser;
    private final ExecutorService batchExecutor;
    private final ExecutorService rowExecutor;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final Set<Long> queued = ConcurrentHashMap.newKeySet();
    private final int maxRows;
    private final long leaseSeconds;

    public SettlementIngestionService(SettlementBatchRepository batchRepository,
                                      SettlementBatchRowRepository rowRepository,
                                      RepaymentService repaymentService,
                                      CsvSettlementParser parser,
                                      ExecutorService settlementBatchExecutor,
                                      ExecutorService settlementRowExecutor,
                                      JdbcTemplate jdbcTemplate,
                                      PlatformTransactionManager transactionManager,
                                      @Value("${settlement.ingestion.max-rows:10000}") int maxRows,
                                      @Value("${settlement.ingestion.lease-seconds:60}") long leaseSeconds) {
        this.batchRepository = batchRepository;
        this.rowRepository = rowRepository;
        this.repaymentService = repaymentService;
        this.parser = parser;
        this.batchExecutor = settlementBatchExecutor;
        this.rowExecutor = settlementRowExecutor;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.maxRows = maxRows;
        this.leaseSeconds = leaseSeconds;
    }

    /** Saves the file's rows and starts processing in the background. */
    public SettlementBatchResponse submitBatch(String sourceFileName, InputStream fileStream, String createdBy) {
        List<SettlementBatchRow> rows = readRows(fileStream);
        if (rows.isEmpty()) {
            throw new BadRequestException("The file has no settlement rows");
        }

        SettlementBatch batch = transactionTemplate.execute(status -> {
            SettlementBatch saved = batchRepository.saveAndFlush(SettlementBatch.builder()
                    .sourceFileName(cleanFileName(sourceFileName))
                    .status(SettlementBatchStatus.RECEIVED)
                    .totalRecords(rows.size())
                    .createdBy(createdBy)
                    .build());
            // Plain JDBC because Hibernate can't batch inserts that use
            // IDENTITY ids; this sends thousands of rows in a few round trips.
            jdbcTemplate.batchUpdate(
                    "INSERT INTO settlement_batch_rows (batch_id, row_number, raw_line, status) VALUES (?, ?, ?, 'PENDING')",
                    rows, 1000, (ps, row) -> {
                        ps.setLong(1, saved.getId());
                        ps.setInt(2, row.getRowNumber());
                        ps.setString(3, row.getRawLine());
                    });
            return saved;
        });

        processInBackground(batch.getId());
        return toResponse(batch, 0, 0, 0);
    }

    public void processInBackground(Long batchId) {
        if (!queued.add(batchId)) {
            return; // already waiting or running here
        }
        batchExecutor.execute(() -> {
            try {
                processBatch(batchId);
            } catch (RuntimeException e) {
                // Rows not finished are still PENDING. The lease runs out and
                // SettlementRecoveryScheduler tries again.
                log.error("Settlement batch {} interrupted, will be resumed", batchId, e);
            } finally {
                queued.remove(batchId);
            }
        });
    }

    /** Processes a batch's PENDING rows, unless another worker already owns it. */
    void processBatch(Long batchId) {
        String owner = UUID.randomUUID().toString();
        if (batchRepository.claim(batchId, owner, leaseSeconds) == 0) {
            return;
        }

        List<SettlementBatchRow> pending;
        while (!(pending = rowRepository.findTop500ByBatchIdAndStatusOrderByRowNumber(
                batchId, SettlementRowStatus.PENDING)).isEmpty()) {
            CompletableFuture.allOf(pending.stream()
                    .map(row -> CompletableFuture.runAsync(() -> processRow(row), rowExecutor))
                    .toArray(CompletableFuture[]::new)).join();

            if (batchRepository.renewLease(batchId, owner, leaseSeconds) == 0) {
                log.warn("Settlement batch {} was taken over by another worker", batchId);
                return;
            }
        }

        int processed = count(batchId, SettlementRowStatus.PROCESSED);
        int duplicates = count(batchId, SettlementRowStatus.DUPLICATE);
        int failed = count(batchId, SettlementRowStatus.FAILED);
        batchRepository.complete(batchId, owner,
                failed > 0 ? SettlementBatchStatus.COMPLETED_WITH_ERRORS : SettlementBatchStatus.COMPLETED,
                processed, duplicates, failed, LocalDateTime.now());
        log.info("Settlement batch {} complete: {} processed, {} duplicate, {} failed",
                batchId, processed, duplicates, failed);
    }

    private void processRow(SettlementBatchRow row) {
        try {
            SettlementRow parsed = parser.parseLine(row.getRawLine());
            RepaymentRequest request = new RepaymentRequest();
            request.setInstallmentId(parsed.installmentId());
            request.setAmountPaid(parsed.amountPaid());
            request.setPaymentDate(parsed.paymentDate());
            request.setExternalReferenceId(parsed.externalTransactionId());

            IdempotentResult result = repaymentService.recordRepaymentIdempotent(request,
                    () -> rowRepository.finishRow(row.getId(), SettlementRowStatus.PROCESSED, null));
            if (result.duplicate()) {
                rowRepository.finishRow(row.getId(), SettlementRowStatus.DUPLICATE, null);
            }
        } catch (TransientDataAccessException | DataAccessResourceFailureException
                 | CannotCreateTransactionException e) {
            // The database is struggling, which isn't the row's fault. Leave
            // it PENDING and stop, so it is retried. Only a row that keeps
            // failing this way is given up, or its batch would never finish.
            rowRepository.countFailedAttempt(row.getId(), MAX_ATTEMPTS,
                    "The database could not save this row after " + MAX_ATTEMPTS + " tries");
            throw e;
        } catch (IllegalArgumentException | BadRequestException | ResourceNotFoundException e) {
            // Our own messages, written for the person who uploaded the file.
            rowRepository.finishRow(row.getId(), SettlementRowStatus.FAILED, shorten(e.getMessage(), 1000));
        } catch (Exception e) {
            // Anything else may contain internals such as SQL: log it only.
            log.error("Settlement batch {} row {} failed", row.getBatchId(), row.getRowNumber(), e);
            rowRepository.finishRow(row.getId(), SettlementRowStatus.FAILED, "This row could not be processed");
        }
    }

    public SettlementBatchResponse getBatch(Long id) {
        return toResponse(findBatch(id));
    }

    public List<SettlementBatchResponse> getRecentBatches() {
        return batchRepository.findTop20ByOrderByIdDesc().stream().map(this::toResponse).toList();
    }

    public List<SettlementRowResponse> getFailures(Long id) {
        findBatch(id);
        return rowRepository.findTop100ByBatchIdAndStatusOrderByRowNumber(id, SettlementRowStatus.FAILED).stream()
                .map(r -> new SettlementRowResponse(r.getRowNumber(), r.getRawLine(), r.getErrorMessage()))
                .toList();
    }

    private SettlementBatch findBatch(Long id) {
        return batchRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Settlement batch not found: " + id));
    }

    private int count(Long batchId, SettlementRowStatus status) {
        return Math.toIntExact(rowRepository.countByBatchIdAndStatus(batchId, status));
    }

    /** Row numbers match the file's real line numbers; blank lines and the header are skipped. */
    private List<SettlementBatchRow> readRows(InputStream fileStream) {
        List<SettlementBatchRow> rows = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(fileStream, StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                // Excel puts an invisible byte-order mark at the start of a
                // CSV, and Postgres text can't store NUL characters.
                line = line.replace("\uFEFF", "").replace("\u0000", "");
                if (line.isBlank() || (rows.isEmpty() && parser.isHeaderLine(line))) {
                    continue;
                }
                if (rows.size() == maxRows) {
                    throw new BadRequestException("The file has more than " + maxRows + " rows; split it up");
                }
                rows.add(SettlementBatchRow.builder().rowNumber(lineNumber).rawLine(line).build());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read settlement file", e);
        }
        return rows;
    }

    private static String cleanFileName(String name) {
        return name == null || name.isBlank() ? "upload.csv" : shorten(name, 255);
    }

    private static String shorten(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    /** Finished batches carry their final counts; unfinished ones are counted live. */
    private SettlementBatchResponse toResponse(SettlementBatch b) {
        if (b.getCompletedAt() != null) {
            return toResponse(b, b.getProcessedCount(), b.getDuplicateCount(), b.getFailedCount());
        }
        return toResponse(b, count(b.getId(), SettlementRowStatus.PROCESSED),
                count(b.getId(), SettlementRowStatus.DUPLICATE), count(b.getId(), SettlementRowStatus.FAILED));
    }

    private SettlementBatchResponse toResponse(SettlementBatch b, int processed, int duplicates, int failed) {
        return SettlementBatchResponse.builder()
                .id(b.getId())
                .sourceFileName(b.getSourceFileName())
                .status(b.getStatus())
                .totalRecords(b.getTotalRecords())
                .processedCount(processed)
                .duplicateCount(duplicates)
                .failedCount(failed)
                .createdAt(b.getCreatedAt())
                .completedAt(b.getCompletedAt())
                .build();
    }
}
