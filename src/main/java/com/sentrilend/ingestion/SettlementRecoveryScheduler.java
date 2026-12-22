package com.sentrilend.ingestion;

import com.sentrilend.repository.SettlementBatchRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * Finishes uploads whose worker died. Runs shortly after startup and then
 * regularly. No ShedLock needed: if several instances find the same batch,
 * the atomic claim in SettlementBatchRepository lets only one have it.
 */
@Component
@RequiredArgsConstructor
public class SettlementRecoveryScheduler {

    private final SettlementBatchRepository batchRepository;
    private final SettlementIngestionService ingestionService;

    @Scheduled(initialDelayString = "${settlement.ingestion.recovery-initial-delay-ms:5000}",
            fixedDelayString = "${settlement.ingestion.recovery-interval-ms:15000}")
    public void resumeUnfinishedBatches() {
        batchRepository.findUnownedUnfinishedIds(LocalDateTime.now()).forEach(ingestionService::processInBackground);
    }
}
