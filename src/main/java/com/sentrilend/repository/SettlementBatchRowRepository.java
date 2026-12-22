package com.sentrilend.repository;

import com.sentrilend.entity.SettlementBatchRow;
import com.sentrilend.enums.SettlementRowStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface SettlementBatchRowRepository extends JpaRepository<SettlementBatchRow, Long> {

    List<SettlementBatchRow> findTop500ByBatchIdAndStatusOrderByRowNumber(Long batchId, SettlementRowStatus status);

    List<SettlementBatchRow> findTop100ByBatchIdAndStatusOrderByRowNumber(Long batchId, SettlementRowStatus status);

    long countByBatchIdAndStatus(Long batchId, SettlementRowStatus status);

    /**
     * Records a row's outcome, once. The PENDING check means a slow worker
     * that lost its lease can't overwrite what the new owner recorded.
     */
    @Transactional
    @Modifying
    @Query("""
            UPDATE SettlementBatchRow r SET r.status = :status, r.errorMessage = :error
            WHERE r.id = :id AND r.status = com.sentrilend.enums.SettlementRowStatus.PENDING""")
    int finishRow(@Param("id") Long id, @Param("status") SettlementRowStatus status, @Param("error") String error);
}
