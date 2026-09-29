package com.sentrilend.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

// NoArgsConstructor/AllArgsConstructor required because this DTO is
// returned from a @Cacheable method (PortfolioService): @Data @Builder
// alone gives Jackson no way to reconstruct the object when deserializing
// a cached value from Redis.
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortfolioSummaryResponse {
    private Long id;
    private LocalDate snapshotDate;
    private Long totalActiveLoans;
    private Long npaLoans;
    private Double npaRate;
    private Double avgHealthScore;
    private BigDecimal totalExposure;
    private BigDecimal homeLoansExposure;
    private BigDecimal personalLoansExposure;
    private BigDecimal vehicleLoansExposure;
    private Long standardCount;
    private Long watchCount;
    private Long stressCount;
    private Long npaCount;
    private LocalDateTime createdAt;
}
