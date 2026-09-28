package com.loanlens.repository;

import com.loanlens.entity.SettlementRecordFailure;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SettlementRecordFailureRepository extends JpaRepository<SettlementRecordFailure, Long> {
    List<SettlementRecordFailure> findByBatchId(Long batchId);
}
