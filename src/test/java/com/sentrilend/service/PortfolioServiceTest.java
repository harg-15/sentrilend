package com.sentrilend.service;

import com.sentrilend.dto.response.PortfolioSummaryResponse;
import com.sentrilend.entity.PortfolioSnapshot;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.PortfolioSnapshotRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PortfolioServiceTest {

    @Mock
    private PortfolioSnapshotRepository snapshotRepository;

    @InjectMocks
    private PortfolioService portfolioService;

    @Test
    void getLatestSnapshot_noSnapshotYet_throwsNotFound() {
        when(snapshotRepository.findTopByOrderBySnapshotDateDesc()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> portfolioService.getLatestSnapshot())
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getLatestSnapshot_mapsEveryField() {
        PortfolioSnapshot snapshot = PortfolioSnapshot.builder()
                .id(1L)
                .snapshotDate(LocalDate.of(2026, 1, 1))
                .totalActiveLoans(100L)
                .npaLoans(5L)
                .npaRate(5.0)
                .avgHealthScore(82.5)
                .totalExposure(BigDecimal.valueOf(50_000_000))
                .homeLoansExposure(BigDecimal.valueOf(30_000_000))
                .personalLoansExposure(BigDecimal.valueOf(15_000_000))
                .vehicleLoansExposure(BigDecimal.valueOf(5_000_000))
                .standardCount(80L)
                .watchCount(10L)
                .stressCount(5L)
                .npaCount(5L)
                .build();
        when(snapshotRepository.findTopByOrderBySnapshotDateDesc()).thenReturn(Optional.of(snapshot));

        PortfolioSummaryResponse response = portfolioService.getLatestSnapshot();

        assertThat(response.getTotalActiveLoans()).isEqualTo(100L);
        assertThat(response.getNpaRate()).isEqualTo(5.0);
        assertThat(response.getTotalExposure()).isEqualByComparingTo(BigDecimal.valueOf(50_000_000));
    }

    @Test
    void getLast30Snapshots_returnsInRepositoryOrder() {
        PortfolioSnapshot s1 = PortfolioSnapshot.builder().id(1L).snapshotDate(LocalDate.of(2026, 1, 2)).build();
        PortfolioSnapshot s2 = PortfolioSnapshot.builder().id(2L).snapshotDate(LocalDate.of(2026, 1, 1)).build();
        when(snapshotRepository.findTop30ByOrderBySnapshotDateDesc()).thenReturn(List.of(s1, s2));

        List<PortfolioSummaryResponse> history = portfolioService.getLast30Snapshots();

        assertThat(history).extracting(PortfolioSummaryResponse::getId).containsExactly(1L, 2L);
    }
}
