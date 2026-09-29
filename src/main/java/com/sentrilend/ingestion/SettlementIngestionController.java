package com.sentrilend.ingestion;

import com.sentrilend.dto.response.SettlementBatchResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;

@RestController
@RequestMapping("/api/settlements")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class SettlementIngestionController {

    private final SettlementIngestionService settlementIngestionService;

    @PostMapping(value = "/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('LOAN_OFFICER','ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public SettlementBatchResponse uploadBatch(@RequestParam("file") MultipartFile file,
                                                Authentication authentication) {
        try {
            return settlementIngestionService.ingestBatch(
                    file.getOriginalFilename(), file.getInputStream(), authentication.getName());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read uploaded settlement file", e);
        }
    }

    @GetMapping("/batch/{id}")
    @PreAuthorize("hasAnyRole('LOAN_OFFICER','RISK_ANALYST','ADMIN')")
    public SettlementBatchResponse getBatch(@PathVariable Long id) {
        return settlementIngestionService.getBatch(id);
    }
}
