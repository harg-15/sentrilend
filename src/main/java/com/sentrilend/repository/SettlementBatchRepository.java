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
              AND (b.leaseUntil IS NULL OR b.leaseUntil < local datetime)
            ORDER BY b.id""")
    List<Long> findUnownedUnfinishedIds();

    /**
     * Takes ownership of a batch. One atomic UPDATE, so when several workers
     * try at once exactly one gets 1 back and the others get 0. Leases use the
     * database's clock, because the clocks of two app servers can differ.
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE SettlementBatch b
            SET b.status = com.sentrilend.enums.SettlementBatchStatus.PROCESSING,
                b.leaseOwner = :owner, b.leaseUntil = local datetime + :seconds second
            WHERE b.id = :id
              AND b.status IN (com.sentrilend.enums.SettlementBatchStatus.RECEIVED,
                               com.sentrilend.enums.SettlementBatchStatus.PROCESSING)
              AND (b.leaseUntil IS NULL OR b.leaseUntil < local datetime)""")
    int claim(@Param("id") Long id, @Param("owner") String owner, @Param("seconds") long seconds);

    /** Extends the lease; returns 0 if another worker has taken the batch over. */
    @Transactional
    @Modifying
    @Query("UPDATE SettlementBatch b SET b.leaseUntil = local datetime + :seconds second WHERE b.id = :id AND b.leaseOwner = :owner")
    int renewLease(@Param("id") Long id, @Param("owner") String owner, @Param("seconds") long seconds);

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
