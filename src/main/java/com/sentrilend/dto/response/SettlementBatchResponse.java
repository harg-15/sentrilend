package com.sentrilend.dto.response;

import com.sentrilend.enums.SettlementBatchStatus;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class SettlementBatchResponse {
    private Long id;
    private String sourceFileName;
    private SettlementBatchStatus status;
    private Integer totalRecords;
    private Integer processedCount;
    private Integer duplicateCount;
    private Integer failedCount;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}
