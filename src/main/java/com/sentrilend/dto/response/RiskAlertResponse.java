package com.sentrilend.dto.response;

import com.sentrilend.enums.AlertStatus;
import com.sentrilend.enums.RiskTier;
import lombok.Builder;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Builder
public class RiskAlertResponse {
    private Long id;
    private Long loanId;
    private String borrowerName;
    private RiskTier previousTier;
    private RiskTier newTier;
    private LocalDateTime alertDate;
    private AlertStatus status;
    private String assignedOfficerUsername;
    private String notes;
}
