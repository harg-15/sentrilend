package com.sentrilend.ingestion;

import com.sentrilend.dto.response.SettlementBatchResponse;
import com.sentrilend.dto.response.SettlementRowResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

@RestController
@RequestMapping("/api/settlements")
@RequiredArgsConstructor
@Tag(name = "Settlements", description = "Bulk settlement file uploads")
@SecurityRequirement(name = "bearerAuth")
public class SettlementIngestionController {

    private final SettlementIngestionService settlementIngestionService;

    @PostMapping(value = "/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('LOAN_OFFICER','ADMIN')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Upload a settlement CSV; it is saved at once and processed in the background")
    public SettlementBatchResponse uploadBatch(@RequestParam("file") MultipartFile file,
                                                Authentication authentication) {
        try {
            return settlementIngestionService.submitBatch(
                    file.getOriginalFilename(), file.getInputStream(), authentication.getName());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read uploaded settlement file", e);
        }
    }

    @GetMapping("/batches")
    @PreAuthorize("hasAnyRole('LOAN_OFFICER','RISK_ANALYST','ADMIN')")
    @Operation(summary = "The 20 most recent uploads")
    public List<SettlementBatchResponse> getRecentBatches() {
        return settlementIngestionService.getRecentBatches();
    }

    @GetMapping("/batch/{id}")
    @PreAuthorize("hasAnyRole('LOAN_OFFICER','RISK_ANALYST','ADMIN')")
    @Operation(summary = "Status and live counts for one upload")
    public SettlementBatchResponse getBatch(@PathVariable Long id) {
        return settlementIngestionService.getBatch(id);
    }

    @GetMapping("/batch/{id}/failures")
    @PreAuthorize("hasAnyRole('LOAN_OFFICER','RISK_ANALYST','ADMIN')")
    @Operation(summary = "Rows that failed, with the reason (first 100)")
    public List<SettlementRowResponse> getFailures(@PathVariable Long id) {
        return settlementIngestionService.getFailures(id);
    }
}
