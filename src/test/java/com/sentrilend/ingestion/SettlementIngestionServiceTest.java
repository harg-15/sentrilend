package com.sentrilend.ingestion;

import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.dto.response.RepaymentResponse;
import com.sentrilend.dto.response.SettlementBatchResponse;
import com.sentrilend.entity.Repayment;
import com.sentrilend.entity.SettlementBatch;
import com.sentrilend.entity.SettlementRecordFailure;
import com.sentrilend.enums.SettlementBatchStatus;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.RepaymentRepository;
import com.sentrilend.repository.SettlementBatchRepository;
import com.sentrilend.repository.SettlementRecordFailureRepository;
import com.sentrilend.service.RepaymentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SettlementIngestionServiceTest {

    @Mock private SettlementBatchRepository batchRepository;
    @Mock private SettlementRecordFailureRepository failureRepository;
    @Mock private RepaymentRepository repaymentRepository;
    @Mock private RepaymentService repaymentService;

    private final CsvSettlementParser parser = new CsvSettlementParser();
    private ExecutorService executor;
    private SettlementIngestionService service;

    @BeforeEach
    void setUp() {
        executor = Executors.newFixedThreadPool(2);
        service = new SettlementIngestionService(
                batchRepository, failureRepository, repaymentRepository, repaymentService, parser, executor);
        // @Value/@PostConstruct don't run outside a Spring container; set
        // the same thing manually so dbConcurrencyLimiter isn't a
        // zero-permit semaphore (which would hang every test forever).
        ReflectionTestUtils.setField(service, "maxConcurrentDbCalls", 10);
        service.initConcurrencyLimiter();

        // Simulates DB auto-assigning an id on first save, same object
        // reference kept thereafter — matches real JPA save() semantics
        // closely enough for these tests. lenient(): the two getBatch(...)
        // tests below never call save(), and strict stubbing would
        // otherwise flag this shared setup as unused for them.
        lenient().when(batchRepository.save(any(SettlementBatch.class))).thenAnswer(inv -> {
            SettlementBatch b = inv.getArgument(0);
            if (b.getId() == null) {
                b.setId(100L);
            }
            return b;
        });
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        executor.shutdown();
        executor.awaitTermination(5, TimeUnit.SECONDS);
    }

    private InputStream csv(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void allNewValidRows_areCountedAsProcessedAndBatchCompletes() {
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(repaymentService.recordRepaymentIdempotent(any(RepaymentRequest.class)))
                .thenReturn(RepaymentResponse.builder().id(1L).build());

        String csvContent = """
                externalTransactionId,installmentId,amountPaid,paymentDate
                gw-txn-1,1,1000.00,2026-01-10
                gw-txn-2,2,2000.00,2026-01-11
                """;

        SettlementBatchResponse response = service.ingestBatch("settlements.csv", csv(csvContent), "officer1");

        assertThat(response.getTotalRecords()).isEqualTo(2);
        assertThat(response.getProcessedCount()).isEqualTo(2);
        assertThat(response.getDuplicateCount()).isZero();
        assertThat(response.getFailedCount()).isZero();
        assertThat(response.getStatus()).isEqualTo(SettlementBatchStatus.COMPLETED);
        verify(repaymentService, times(2)).recordRepaymentIdempotent(any(RepaymentRequest.class));
    }

    @Test
    void fileWithoutHeaderRow_treatsFirstLineAsData() {
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(repaymentService.recordRepaymentIdempotent(any(RepaymentRequest.class)))
                .thenReturn(RepaymentResponse.builder().id(1L).build());

        String csvContent = "gw-txn-1,1,1000.00,2026-01-10\n";

        SettlementBatchResponse response = service.ingestBatch("no-header.csv", csv(csvContent), "officer1");

        assertThat(response.getTotalRecords()).isEqualTo(1);
        assertThat(response.getProcessedCount()).isEqualTo(1);
    }

    @Test
    void rowAlreadySeen_isCountedAsDuplicateNotProcessed() {
        Repayment existing = Repayment.builder().id(9L).build();
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(1L, "gw-txn-1"))
                .thenReturn(Optional.of(existing));
        when(repaymentService.recordRepaymentIdempotent(any(RepaymentRequest.class)))
                .thenReturn(RepaymentResponse.builder().id(9L).build());

        String csvContent = "externalTransactionId,installmentId,amountPaid,paymentDate\ngw-txn-1,1,1000.00,2026-01-10\n";

        SettlementBatchResponse response = service.ingestBatch("dup.csv", csv(csvContent), "officer1");

        assertThat(response.getProcessedCount()).isZero();
        assertThat(response.getDuplicateCount()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo(SettlementBatchStatus.COMPLETED);
    }

    @Test
    void malformedRow_isRecordedAsFailureAndDoesNotAbortTheBatch() {
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(repaymentService.recordRepaymentIdempotent(any(RepaymentRequest.class)))
                .thenReturn(RepaymentResponse.builder().id(1L).build());
        when(batchRepository.getReferenceById(100L)).thenReturn(SettlementBatch.builder().id(100L).build());

        String csvContent = """
                externalTransactionId,installmentId,amountPaid,paymentDate
                gw-txn-1,1,1000.00,2026-01-10
                gw-txn-2,not-a-number,2000.00,2026-01-11
                """;

        SettlementBatchResponse response = service.ingestBatch("mixed.csv", csv(csvContent), "officer1");

        assertThat(response.getTotalRecords()).isEqualTo(2);
        assertThat(response.getProcessedCount()).isEqualTo(1);
        assertThat(response.getFailedCount()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo(SettlementBatchStatus.COMPLETED_WITH_ERRORS);

        ArgumentCaptor<SettlementRecordFailure> captor = ArgumentCaptor.forClass(SettlementRecordFailure.class);
        verify(failureRepository).save(captor.capture());
        assertThat(captor.getValue().getRowNumber()).isEqualTo(3); // header is row 1, this is the 2nd data row
        assertThat(captor.getValue().getErrorMessage()).contains("installmentId");
    }

    @Test
    void recordRepaymentThrowing_isRecordedAsFailureAndDoesNotAbortTheBatch() {
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(repaymentService.recordRepaymentIdempotent(any(RepaymentRequest.class)))
                .thenThrow(new ResourceNotFoundException("Installment not found: 999"));
        when(batchRepository.getReferenceById(100L)).thenReturn(SettlementBatch.builder().id(100L).build());

        String csvContent = "externalTransactionId,installmentId,amountPaid,paymentDate\ngw-txn-1,999,1000.00,2026-01-10\n";

        SettlementBatchResponse response = service.ingestBatch("unknown-installment.csv", csv(csvContent), "officer1");

        assertThat(response.getFailedCount()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo(SettlementBatchStatus.COMPLETED_WITH_ERRORS);
    }

    @Test
    void getBatch_unknownId_throwsNotFound() {
        when(batchRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getBatch(999L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getBatch_found_mapsAllFields() {
        SettlementBatch batch = SettlementBatch.builder()
                .id(5L).sourceFileName("f.csv").status(SettlementBatchStatus.COMPLETED)
                .totalRecords(10).processedCount(9).duplicateCount(1).failedCount(0)
                .build();
        when(batchRepository.findById(5L)).thenReturn(Optional.of(batch));

        SettlementBatchResponse response = service.getBatch(5L);

        assertThat(response.getId()).isEqualTo(5L);
        assertThat(response.getTotalRecords()).isEqualTo(10);
        assertThat(response.getProcessedCount()).isEqualTo(9);
    }
}
