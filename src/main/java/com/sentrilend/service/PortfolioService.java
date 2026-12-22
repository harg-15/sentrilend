package com.sentrilend.service;

import com.sentrilend.dto.response.PortfolioSummaryResponse;
import com.sentrilend.entity.PortfolioSnapshot;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.PortfolioSnapshotRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Read-heavy, write-rarely: a snapshot is written once a day
 * (PortfolioSnapshotScheduler) but this is read on every portfolio
 * dashboard load. Cached in Redis (cache name "portfolio-snapshot", see
 * application.properties for TTL) — the scheduler evicts both entries
 * (@CacheEvict, allEntries=true) whenever it writes a new snapshot, so a
 * cached read is never more than one write-cycle stale, and never stale at
 * all in the common case (nothing changes between daily snapshots).
 */
@Service
@RequiredArgsConstructor
public class PortfolioService {

    private final PortfolioSnapshotRepository snapshotRepository;

    @Cacheable(cacheNames = "portfolio-snapshot", key = "'latest'")
    public PortfolioSummaryResponse getLatestSnapshot() {
        PortfolioSnapshot snapshot = snapshotRepository.findTopByOrderBySnapshotDateDesc()
                .orElseThrow(() -> new ResourceNotFoundException("No portfolio snapshot available yet"));
        return mapToResponse(snapshot);
    }

    @Cacheable(cacheNames = "portfolio-snapshot", key = "'last30'")
    public List<PortfolioSummaryResponse> getLast30Snapshots() {
        // An ArrayList, not Stream.toList(): the cache's JSON serializer leaves
        // the type off that list's final class, and then can't read it back.
        return snapshotRepository.findTop30ByOrderBySnapshotDateDesc().stream()
                .map(this::mapToResponse).collect(Collectors.toCollection(ArrayList::new));
    }

    private PortfolioSummaryResponse mapToResponse(PortfolioSnapshot s) {
        return PortfolioSummaryResponse.builder()
                .id(s.getId())
                .snapshotDate(s.getSnapshotDate())
                .totalActiveLoans(s.getTotalActiveLoans())
                .npaLoans(s.getNpaLoans())
                .npaRate(s.getNpaRate())
                .avgHealthScore(s.getAvgHealthScore())
                .totalExposure(s.getTotalExposure())
                .homeLoansExposure(s.getHomeLoansExposure())
                .personalLoansExposure(s.getPersonalLoansExposure())
                .vehicleLoansExposure(s.getVehicleLoansExposure())
                .standardCount(s.getStandardCount())
                .watchCount(s.getWatchCount())
                .stressCount(s.getStressCount())
                .npaCount(s.getNpaCount())
                .createdAt(s.getCreatedAt())
                .build();
    }
}
