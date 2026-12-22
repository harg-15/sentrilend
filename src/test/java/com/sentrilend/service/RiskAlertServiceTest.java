package com.sentrilend.service;

import com.sentrilend.dto.response.RiskAlertResponse;
import com.sentrilend.entity.Borrower;
import com.sentrilend.entity.Loan;
import com.sentrilend.entity.RiskAlert;
import com.sentrilend.entity.User;
import com.sentrilend.enums.AlertStatus;
import com.sentrilend.enums.RiskTier;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.RiskAlertRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RiskAlertServiceTest {

    private static final com.sentrilend.entity.User ADMIN =
            com.sentrilend.entity.User.builder().id(1L).role(com.sentrilend.enums.Role.ADMIN).build();

    @Mock
    private RiskAlertRepository riskAlertRepository;

    @InjectMocks
    private RiskAlertService riskAlertService;

    private RiskAlert buildAlert() {
        Borrower borrower = Borrower.builder().id(1L).fullName("Vikram Shah").build();
        Loan loan = Loan.builder().id(10L).borrower(borrower).build();
        User officer = User.builder().id(4L).username("officer.k").build();
        return RiskAlert.builder()
                .id(100L)
                .loan(loan)
                .previousTier(RiskTier.STANDARD)
                .newTier(RiskTier.WATCH)
                .status(AlertStatus.OPEN)
                .assignedOfficer(officer)
                .build();
    }

    @Test
    void getAllAlerts_mapsBorrowerNameFromLoan() {
        when(riskAlertRepository.findAll()).thenReturn(List.of(buildAlert()));

        List<RiskAlertResponse> alerts = riskAlertService.getAllAlerts();

        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).getBorrowerName()).isEqualTo("Vikram Shah");
        assertThat(alerts.get(0).getAssignedOfficerUsername()).isEqualTo("officer.k");
    }

    @Test
    void getAllAlerts_unassignedOfficer_mapsToNullUsername() {
        RiskAlert unassigned = buildAlert();
        unassigned.setAssignedOfficer(null);
        when(riskAlertRepository.findAll()).thenReturn(List.of(unassigned));

        List<RiskAlertResponse> alerts = riskAlertService.getAllAlerts();

        assertThat(alerts.get(0).getAssignedOfficerUsername()).isNull();
    }

    @Test
    void updateAlertStatus_unknownAlert_throwsNotFound() {
        when(riskAlertRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> riskAlertService.updateAlertStatus(999L, AlertStatus.RESOLVED, "done", ADMIN))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateAlertStatus_updatesStatusAndNotes() {
        RiskAlert existing = buildAlert();
        when(riskAlertRepository.findById(100L)).thenReturn(Optional.of(existing));
        when(riskAlertRepository.save(existing)).thenReturn(existing);

        RiskAlertResponse response = riskAlertService.updateAlertStatus(100L, AlertStatus.ACKNOWLEDGED, "reviewing", ADMIN);

        assertThat(response.getStatus()).isEqualTo(AlertStatus.ACKNOWLEDGED);
        assertThat(response.getNotes()).isEqualTo("reviewing");
    }

    @Test
    void updateAlertStatus_blankNotes_leavesExistingNotesUntouched() {
        RiskAlert existing = buildAlert();
        existing.setNotes("original note");
        when(riskAlertRepository.findById(100L)).thenReturn(Optional.of(existing));
        when(riskAlertRepository.save(existing)).thenReturn(existing);

        RiskAlertResponse response = riskAlertService.updateAlertStatus(100L, AlertStatus.RESOLVED, "  ", ADMIN);

        assertThat(response.getNotes()).isEqualTo("original note");
    }
}
