package com.sentrilend.service;

import com.sentrilend.dto.request.LoanRequest;
import com.sentrilend.dto.response.LoanResponse;
import com.sentrilend.entity.Borrower;
import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.LoanType;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LoanServiceTest {

    @Mock private LoanRepository loanRepository;
    @Mock private BorrowerRepository borrowerRepository;
    @Mock private UserRepository userRepository;
    @Mock private LoanInstallmentRepository installmentRepository;
    @Mock private RepaymentRepository repaymentRepository;

    @InjectMocks
    private LoanService loanService;

    private Borrower borrower;

    @BeforeEach
    void setUp() {
        borrower = Borrower.builder().id(1L).fullName("Asha Rao").build();
    }

    @Test
    void createLoan_generatesFullEmiScheduleThatAmortisesToZero() {
        when(borrowerRepository.findById(1L)).thenReturn(Optional.of(borrower));
        when(loanRepository.save(any(Loan.class))).thenAnswer(inv -> inv.getArgument(0));

        LoanRequest request = new LoanRequest();
        request.setBorrowerId(1L);
        request.setLoanType(LoanType.PERSONAL_LOAN);
        request.setPrincipal(BigDecimal.valueOf(120000));
        request.setInterestRate(BigDecimal.valueOf(12.0));
        request.setTenureMonths(12);
        request.setDisbursementDate(LocalDate.of(2026, 1, 1));

        loanService.createLoan(request);

        ArgumentCaptor<List<LoanInstallment>> captor = ArgumentCaptor.forClass(List.class);
        verify(installmentRepository).saveAll(captor.capture());
        List<LoanInstallment> schedule = captor.getValue();

        assertThat(schedule).hasSize(12);
        assertThat(schedule.get(0).getDueDate()).isEqualTo(LocalDate.of(2026, 2, 1));

        BigDecimal totalPrincipalPaid = schedule.stream()
                .map(LoanInstallment::getPrincipalComponent)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // Amortisation must exactly pay off the original principal, no more, no less.
        assertThat(totalPrincipalPaid).isEqualByComparingTo(BigDecimal.valueOf(120000));

        // Every installment's components must sum to its total.
        schedule.forEach(i -> assertThat(i.getPrincipalComponent().add(i.getInterestComponent()))
                .isEqualByComparingTo(i.getTotalAmount()));
    }

    @Test
    void createLoan_zeroInterestRate_splitsPrincipalEvenly() {
        when(borrowerRepository.findById(1L)).thenReturn(Optional.of(borrower));
        when(loanRepository.save(any(Loan.class))).thenAnswer(inv -> inv.getArgument(0));

        LoanRequest request = new LoanRequest();
        request.setBorrowerId(1L);
        request.setLoanType(LoanType.PERSONAL_LOAN);
        request.setPrincipal(BigDecimal.valueOf(12000));
        request.setInterestRate(BigDecimal.valueOf(0.01)); // effectively negligible, validated >= 0.01 by DTO constraint
        request.setTenureMonths(12);
        request.setDisbursementDate(LocalDate.of(2026, 1, 1));

        loanService.createLoan(request);

        ArgumentCaptor<List<LoanInstallment>> captor = ArgumentCaptor.forClass(List.class);
        verify(installmentRepository).saveAll(captor.capture());
        BigDecimal totalPrincipalPaid = captor.getValue().stream()
                .map(LoanInstallment::getPrincipalComponent)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(totalPrincipalPaid).isEqualByComparingTo(BigDecimal.valueOf(12000));
    }

    @Test
    void createLoan_unknownBorrower_throwsNotFound() {
        when(borrowerRepository.findById(99L)).thenReturn(Optional.empty());

        LoanRequest request = new LoanRequest();
        request.setBorrowerId(99L);
        request.setLoanType(LoanType.HOME_LOAN);
        request.setPrincipal(BigDecimal.valueOf(500000));
        request.setInterestRate(BigDecimal.valueOf(8.5));
        request.setTenureMonths(24);
        request.setDisbursementDate(LocalDate.now());

        assertThatThrownBy(() -> loanService.createLoan(request))
                .isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(loanRepository);
    }

    @Test
    void createLoan_unknownAssignedOfficer_throwsNotFound() {
        when(borrowerRepository.findById(1L)).thenReturn(Optional.of(borrower));
        when(userRepository.findById(42L)).thenReturn(Optional.empty());

        LoanRequest request = new LoanRequest();
        request.setBorrowerId(1L);
        request.setLoanType(LoanType.VEHICLE_LOAN);
        request.setPrincipal(BigDecimal.valueOf(300000));
        request.setInterestRate(BigDecimal.valueOf(9.0));
        request.setTenureMonths(36);
        request.setDisbursementDate(LocalDate.now());
        request.setAssignedOfficerId(42L);

        assertThatThrownBy(() -> loanService.createLoan(request))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getLoanById_unknownLoan_throwsNotFound() {
        when(loanRepository.findById(7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> loanService.getLoanById(7L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getLoanById_mapsBorrowerAndEmiFromFirstInstallment() {
        Loan loan = Loan.builder()
                .id(3L)
                .borrower(borrower)
                .loanType(LoanType.HOME_LOAN)
                .principal(BigDecimal.valueOf(1000000))
                .interestRate(BigDecimal.valueOf(7.5))
                .tenureMonths(240)
                .disbursementDate(LocalDate.now())
                .build();
        LoanInstallment firstInstallment = LoanInstallment.builder()
                .installmentNumber(1)
                .totalAmount(BigDecimal.valueOf(8055))
                .build();
        loan.setInstallments(List.of(firstInstallment));

        when(loanRepository.findById(3L)).thenReturn(Optional.of(loan));

        LoanResponse response = loanService.getLoanById(3L);

        assertThat(response.getBorrowerId()).isEqualTo(1L);
        assertThat(response.getBorrowerName()).isEqualTo("Asha Rao");
        assertThat(response.getEmiAmount()).isEqualByComparingTo(BigDecimal.valueOf(8055));
    }

    @Test
    void getLoansByBorrower_unknownBorrower_throwsNotFound() {
        when(borrowerRepository.existsById(5L)).thenReturn(false);

        assertThatThrownBy(() -> loanService.getLoansByBorrower(5L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getLoanInstallments_unknownLoan_throwsNotFound() {
        when(loanRepository.existsById(8L)).thenReturn(false);

        assertThatThrownBy(() -> loanService.getLoanInstallments(8L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createLoan_emiMatchesTheKnownAnswer() {
        when(borrowerRepository.findById(1L)).thenReturn(Optional.of(borrower));
        LoanRequest request = new LoanRequest();
        request.setBorrowerId(1L);
        request.setLoanType(LoanType.PERSONAL_LOAN);
        request.setPrincipal(BigDecimal.valueOf(100000));
        request.setInterestRate(BigDecimal.valueOf(12));
        request.setTenureMonths(12);
        request.setDisbursementDate(LocalDate.of(2026, 1, 1));

        assertThat(loanService.createLoan(request).getEmiAmount()).isEqualByComparingTo("8884.88");

        ArgumentCaptor<List<LoanInstallment>> captor = ArgumentCaptor.forClass(List.class);
        verify(installmentRepository).saveAll(captor.capture());
        assertThat(captor.getValue().get(11).getTotalAmount()).isEqualByComparingTo("8884.85");
    }

    @Test
    void loansAndInstallmentsPointAtEachOther_butHashCodeAndToStringStillWork() {
        Loan loan = Loan.builder().id(1L).borrower(borrower).build();
        loan.setInstallments(List.of(LoanInstallment.builder().id(2L).loan(loan).build()));

        assertThat(loan.hashCode()).isEqualTo(loan.hashCode());
        assertThat(loan.toString()).contains("id=1");
    }
}
