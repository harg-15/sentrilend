package com.sentrilend.service;

import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.dto.response.RepaymentResponse;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.exception.BadRequestException;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.repository.RepaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RepaymentServiceTest {

    @Mock
    private RepaymentRepository repaymentRepository;

    @Mock
    private LoanInstallmentRepository installmentRepository;

    @Mock
    private PlatformTransactionManager transactionManager;


    @InjectMocks
    private RepaymentService repaymentService;

    private LoanInstallment installment;

    @BeforeEach
    void setUp() {
        installment = LoanInstallment.builder()
                .id(1L)
                .installmentNumber(3)
                .dueDate(LocalDate.of(2026, 1, 10))
                .principalComponent(BigDecimal.valueOf(9000))
                .interestComponent(BigDecimal.valueOf(1000))
                .totalAmount(BigDecimal.valueOf(10000))
                .status(InstallmentStatus.PENDING)
                .build();
    }

    @Test
    void fullOnTimePayment_marksInstallmentPaidWithZeroDaysLate() {
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));
        when(repaymentRepository.sumAmountPaidByInstallment(1L)).thenReturn(BigDecimal.ZERO);
        when(repaymentRepository.saveAndFlush(any(Repayment.class))).thenAnswer(inv -> inv.getArgument(0));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.of(2026, 1, 10));

        RepaymentResponse response = repaymentService.recordRepayment(request);

        assertThat(response.getDaysLate()).isZero();
        assertThat(response.getIsPartial()).isFalse();
        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PAID);
        verify(installmentRepository).save(installment);
    }

    @Test
    void latePayment_computesDaysLateFromDueDate() {
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));
        when(repaymentRepository.sumAmountPaidByInstallment(1L)).thenReturn(BigDecimal.ZERO);
        when(repaymentRepository.saveAndFlush(any(Repayment.class))).thenAnswer(inv -> inv.getArgument(0));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.of(2026, 1, 17));

        RepaymentResponse response = repaymentService.recordRepayment(request);

        assertThat(response.getDaysLate()).isEqualTo(7);
    }

    @Test
    void partialPayment_marksInstallmentPartiallyPaid() {
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));
        when(repaymentRepository.sumAmountPaidByInstallment(1L)).thenReturn(BigDecimal.ZERO);
        when(repaymentRepository.saveAndFlush(any(Repayment.class))).thenAnswer(inv -> inv.getArgument(0));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(4000));
        request.setPaymentDate(LocalDate.of(2026, 1, 10));

        RepaymentResponse response = repaymentService.recordRepayment(request);

        assertThat(response.getIsPartial()).isTrue();
        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PARTIALLY_PAID);
    }

    @Test
    void secondPartialPaymentCompletingTheBalance_marksInstallmentPaid() {
        installment.setStatus(InstallmentStatus.PARTIALLY_PAID);
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));
        when(repaymentRepository.sumAmountPaidByInstallment(1L)).thenReturn(BigDecimal.valueOf(4000));
        when(repaymentRepository.saveAndFlush(any(Repayment.class))).thenAnswer(inv -> inv.getArgument(0));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(6000));
        request.setPaymentDate(LocalDate.of(2026, 1, 10));

        repaymentService.recordRepayment(request);

        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PAID);
    }

    @Test
    void alreadyPaidInstallment_rejectsFurtherPayment() {
        installment.setStatus(InstallmentStatus.PAID);
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(100));
        request.setPaymentDate(LocalDate.of(2026, 1, 10));

        assertThatThrownBy(() -> repaymentService.recordRepayment(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("already fully paid");

        verify(repaymentRepository, never()).saveAndFlush(any());
    }

    @Test
    void nonPositiveAmount_isRejected() {
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.ZERO);
        request.setPaymentDate(LocalDate.of(2026, 1, 10));

        assertThatThrownBy(() -> repaymentService.recordRepayment(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("must be positive");
    }

    @Test
    void unknownInstallment_throwsNotFound() {
        when(installmentRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(99L);
        request.setAmountPaid(BigDecimal.TEN);
        request.setPaymentDate(LocalDate.now());

        assertThatThrownBy(() -> repaymentService.recordRepayment(request))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void recordRepaymentIdempotent_missingExternalReferenceId_isRejected() {
        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.TEN);
        request.setPaymentDate(LocalDate.now());
        // externalReferenceId deliberately left null

        assertThatThrownBy(() -> repaymentService.recordRepaymentIdempotent(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("externalReferenceId");

        verifyNoInteractions(installmentRepository);
    }

    @Test
    void recordRepaymentIdempotent_seenBefore_returnsExistingWithoutTouchingInstallment() {
        Repayment existing = Repayment.builder().id(9L).installment(installment)
                .amountPaid(BigDecimal.valueOf(10000)).paymentDate(LocalDate.now())
                .daysLate(0).isPartial(false).externalReferenceId("gw-txn-123").build();
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(1L, "gw-txn-123"))
                .thenReturn(Optional.of(existing));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.now());
        request.setExternalReferenceId("gw-txn-123");

        RepaymentResponse response = repaymentService.recordRepaymentIdempotent(request);

        assertThat(response.getId()).isEqualTo(9L);
        verifyNoInteractions(installmentRepository);
        verify(repaymentRepository, never()).saveAndFlush(any());
    }

    @Test
    void recordRepaymentIdempotent_newEvent_insertsAndMarksInstallmentPaid() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(1L, "gw-txn-new"))
                .thenReturn(Optional.empty());
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));
        when(repaymentRepository.sumAmountPaidByInstallment(1L)).thenReturn(BigDecimal.ZERO);
        when(repaymentRepository.saveAndFlush(any(Repayment.class))).thenAnswer(inv -> inv.getArgument(0));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.of(2026, 1, 10));
        request.setExternalReferenceId("gw-txn-new");

        repaymentService.recordRepaymentIdempotent(request);

        assertThat(installment.getStatus()).isEqualTo(InstallmentStatus.PAID);
    }

    @Test
    void recordRepaymentIdempotent_losesRaceAtFlush_returnsWinnersRecordInsteadOfErroring() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(1L, "gw-txn-race"))
                .thenReturn(Optional.empty()) // pre-check: not seen yet
                .thenReturn(Optional.empty()) // re-check while holding the installment lock
                .thenReturn(Optional.of(       // post-conflict lookup: winner's row
                        Repayment.builder().id(42L).installment(installment)
                                .amountPaid(BigDecimal.valueOf(10000)).paymentDate(LocalDate.now())
                                .daysLate(0).isPartial(false).externalReferenceId("gw-txn-race").build()));
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));
        when(repaymentRepository.sumAmountPaidByInstallment(1L)).thenReturn(BigDecimal.ZERO);
        when(repaymentRepository.saveAndFlush(any(Repayment.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key: uq_repayment_installment_external_ref"));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.now());
        request.setExternalReferenceId("gw-txn-race");

        RepaymentResponse response = repaymentService.recordRepaymentIdempotent(request);

        assertThat(response.getId()).isEqualTo(42L);
        // The loser must not have mutated installment state — only the
        // winning insert's own (separate, already-committed) call did.
        verify(installmentRepository, never()).save(any());
    }

    @Test
    void recordRepaymentIdempotent_committedWhileWaitingForInstallmentLock_isADuplicate() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        installment.setStatus(InstallmentStatus.PAID); // the other copy paid it in full
        when(repaymentRepository.findByInstallmentIdAndExternalReferenceId(1L, "gw-txn-wait"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(Repayment.builder().id(5L).installment(installment)
                        .amountPaid(BigDecimal.valueOf(10000)).paymentDate(LocalDate.now())
                        .daysLate(0).isPartial(false).externalReferenceId("gw-txn-wait").build()));
        when(installmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(installment));

        RepaymentRequest request = new RepaymentRequest();
        request.setInstallmentId(1L);
        request.setAmountPaid(BigDecimal.valueOf(10000));
        request.setPaymentDate(LocalDate.now());
        request.setExternalReferenceId("gw-txn-wait");
        Runnable onNewPayment = mock(Runnable.class);

        var result = repaymentService.recordRepaymentIdempotent(request, onNewPayment);

        assertThat(result.duplicate()).isTrue();
        verifyNoInteractions(onNewPayment);
        verify(repaymentRepository, never()).saveAndFlush(any());
    }

    @Test
    void getLoanRepaymentHistory_mapsEveryRepayment() {
        Repayment r1 = Repayment.builder().id(1L).installment(installment)
                .amountPaid(BigDecimal.TEN).paymentDate(LocalDate.now()).daysLate(0).isPartial(false).build();
        Repayment r2 = Repayment.builder().id(2L).installment(installment)
                .amountPaid(BigDecimal.ONE).paymentDate(LocalDate.now()).daysLate(2).isPartial(true).build();
        when(repaymentRepository.findRepaymentHistoryByLoan(5L)).thenReturn(List.of(r1, r2));

        List<RepaymentResponse> history = repaymentService.getLoanRepaymentHistory(5L);

        assertThat(history).hasSize(2);
        assertThat(history.get(0).getId()).isEqualTo(1L);
        assertThat(history.get(1).getDaysLate()).isEqualTo(2);
    }
}
