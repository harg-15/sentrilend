package com.sentrilend.ingestion;

import com.sentrilend.exception.BadRequestException;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.SettlementBatchRepository;
import com.sentrilend.repository.SettlementBatchRowRepository;
import com.sentrilend.service.RepaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** The rules that need no database. SettlementCrashRecoveryTest covers the rest on real Postgres. */
@ExtendWith(MockitoExtension.class)
class SettlementIngestionServiceTest {

    @Mock private SettlementBatchRepository batchRepository;
    @Mock private SettlementBatchRowRepository rowRepository;
    @Mock private RepaymentService repaymentService;
    @Mock private ExecutorService executor;
    @Mock private JdbcTemplate jdbcTemplate;
    @Mock private PlatformTransactionManager transactionManager;

    private SettlementIngestionService service;

    @BeforeEach
    void setUp() {
        service = new SettlementIngestionService(batchRepository, rowRepository, repaymentService,
                new CsvSettlementParser(), executor, executor, jdbcTemplate, transactionManager, 3, 60);
    }

    private void submit(String csv) {
        service.submitBatch("f.csv", new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), "officer");
    }

    @Test
    void fileWithOnlyAHeader_isRejectedAndNothingIsSaved() {
        assertThatThrownBy(() -> submit("externalTransactionId,installmentId,amountPaid,paymentDate\n\n"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("no settlement rows");
        verifyNoInteractions(batchRepository, jdbcTemplate, executor);
    }

    @Test
    void fileOverTheRowLimit_isRejectedAndNothingIsSaved() {
        assertThatThrownBy(() -> submit("a,1,1,2026-01-01\n".repeat(4)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("more than 3 rows");
        verifyNoInteractions(batchRepository, jdbcTemplate, executor);
    }

    @Test
    void batchOwnedByAnotherWorker_isLeftAlone() {
        when(batchRepository.claim(eq(7L), any(), anyLong())).thenReturn(0);

        service.processBatch(7L);

        verifyNoInteractions(rowRepository, repaymentService);
    }

    @Test
    void unknownBatch_isNotFound() {
        when(batchRepository.findById(999L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getBatch(999L)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getFailures(999L)).isInstanceOf(ResourceNotFoundException.class);
    }
}
