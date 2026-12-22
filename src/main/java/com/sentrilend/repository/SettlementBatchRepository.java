package com.sentrilend.repository;

import com.sentrilend.entity.SettlementBatch;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

public interface SettlementBatchRepository extends JpaRepository<SettlementBatch, Long> {

    List<SettlementBatch> findTop20ByOrderByIdDesc();

    /** Batches nobody is working on: never started, or their worker's lease ran out. */
    @Query("""
            SELECT b.id FROM SettlementBatch b
            WHERE b.status IN (com.sentrilend.enums.SettlementBatchStatus.RECEIVED,
                               com.sentrilend.enums.SettlementBatchStatus.PROCESSING)
              AND (b.leaseUntil IS NULL OR b.leaseUntil < :now)
            ORDER BY b.id""")
    List<Long> findUnownedUnfinishedIds(@Param("now") LocalDateTime now);

    /**
     * Takes ownership of a batch. One atomic UPDATE, so when several workers
     * try at once exactly one gets 1 back and the others get 0.
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE SettlementBatch b
            SET b.status = com.sentrilend.enums.SettlementBatchStatus.PROCESSING,
                b.leaseOwner = :owner, b.leaseUntil = :until
            WHERE b.id = :id
              AND b.status IN (com.sentrilend.enums.SettlementBatchStatus.RECEIVED,
                               com.sentrilend.enums.SettlementBatchStatus.PROCESSING)
              AND (b.leaseUntil IS NULL OR b.leaseUntil < :now)""")
    int claim(@Param("id") Long id, @Param("owner") String owner,
              @Param("now") LocalDateTime now, @Param("until") LocalDateTime until);

    /** Extends the lease; returns 0 if another worker has taken the batch over. */
    @Transactional
    @Modifying
    @Query("UPDATE SettlementBatch b SET b.leaseUntil = :until WHERE b.id = :id AND b.leaseOwner = :owner")
    int renewLease(@Param("id") Long id, @Param("owner") String owner, @Param("until") LocalDateTime until);

    @Transactional
    @Modifying
    @Query("""
            UPDATE SettlementBatch b
            SET b.status = :status, b.processedCount = :processed, b.duplicateCount = :duplicates,
                b.failedCount = :failed, b.completedAt = :completedAt, b.leaseOwner = NULL, b.leaseUntil = NULL
            WHERE b.id = :id AND b.leaseOwner = :owner""")
    int complete(@Param("id") Long id, @Param("owner") String owner,
                 @Param("status") com.sentrilend.enums.SettlementBatchStatus status,
                 @Param("processed") int processed, @Param("duplicates") int duplicates,
                 @Param("failed") int failed, @Param("completedAt") LocalDateTime completedAt);
}
