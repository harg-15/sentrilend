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
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class RepaymentService {

    private final RepaymentRepository repaymentRepository;
    private final LoanInstallmentRepository installmentRepository;
    private final PlatformTransactionManager transactionManager;

    /**
     * Records a payment that carries no reference. The installment is locked
     * first, so if a full payment is sent twice at once the second one waits,
     * sees the first, and is refused because nothing is left to pay. Two equal
     * part-payments can't be told from a repeat; send a reference for that.
     */
    @Transactional
    public RepaymentResponse recordRepayment(RepaymentRequest request) {
        return mapToResponse(insertRepaymentAndUpdateInstallment(request, lockInstallment(request.getInstallmentId())));
    }

    private LoanInstallment lockInstallment(Long id) {
        return installmentRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Installment not found: " + id));
    }

    /**
     * For payments that can arrive more than once, such as a settlement file
     * uploaded twice. The external reference says which real payment this is,
     * and each one is recorded only once:
     * <ol>
     *   <li>If it is already recorded, return that.</li>
     *   <li>Otherwise lock the installment and look again, because another
     *       copy may have been recorded while this one waited.</li>
     *   <li>The {@code UNIQUE(installment_id, external_reference_id)}
     *       constraint is the final guarantee, whatever the code does.</li>
     * </ol>
     */
    public RepaymentResponse recordRepaymentIdempotent(RepaymentRequest request) {
        return recordRepaymentIdempotent(request, () -> { }).repayment();
    }

    /**
     * Same as above, but also runs {@code onNewPayment} inside the payment's
     * own transaction. Bulk ingestion uses it to mark the file row as done:
     * the payment and the mark commit together or not at all, so after a
     * crash a row is never paid but still listed as pending.
     */
    public IdempotentResult recordRepaymentIdempotent(RepaymentRequest request, Runnable onNewPayment) {
        if (request.getExternalReferenceId() == null || request.getExternalReferenceId().isBlank()) {
            throw new BadRequestException("externalReferenceId is required for idempotent repayment recording");
        }

        Optional<Repayment> alreadyProcessed = findExisting(request);
        if (alreadyProcessed.isPresent()) {
            return duplicateOf(alreadyProcessed.get(), request);
        }

        try {
            return new TransactionTemplate(transactionManager).execute(status -> {
                LoanInstallment installment = lockInstallment(request.getInstallmentId());
                Optional<Repayment> recordedMeanwhile = findExisting(request);
                if (recordedMeanwhile.isPresent()) {
                    return duplicateOf(recordedMeanwhile.get(), request);
                }
                Repayment saved = insertRepaymentAndUpdateInstallment(request, installment);
                onNewPayment.run();
                return new IdempotentResult(mapToResponse(saved), false);
            });
        } catch (DataIntegrityViolationException alreadyRecorded) {
            // A failed statement ends a Postgres transaction, so this lookup
            // has to happen outside the one above.
            return findExisting(request)
                    .map(existing -> duplicateOf(existing, request))
                    .orElseThrow(() -> alreadyRecorded);
        }
    }

    /** @param duplicate true if this event had already been recorded earlier. */
    public record IdempotentResult(RepaymentResponse repayment, boolean duplicate) {}

    private Optional<Repayment> findExisting(RepaymentRequest request) {
        return repaymentRepository.findByInstallmentIdAndExternalReferenceId(
                request.getInstallmentId(), request.getExternalReferenceId());
    }

    /** Same reference and same amount is a repeat. A different amount is a mistake somebody has to look at. */
    private IdempotentResult duplicateOf(Repayment existing, RepaymentRequest request) {
        if (existing.getAmountPaid().compareTo(request.getAmountPaid()) != 0) {
            throw new BadRequestException("Payment " + request.getExternalReferenceId() + " is already recorded with "
                    + existing.getAmountPaid().toPlainString() + ", not " + request.getAmountPaid().toPlainString());
        }
        return new IdempotentResult(mapToResponse(existing), true);
    }

    private Repayment insertRepaymentAndUpdateInstallment(RepaymentRequest request, LoanInstallment installment) {
        if (installment.getStatus() == InstallmentStatus.PAID) {
            throw new BadRequestException("Installment is already fully paid");
        }
        if (request.getAmountPaid().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Payment amount must be positive");
        }
        if (request.getPaymentDate().isAfter(LocalDate.now())) {
            throw new BadRequestException("Payment date can't be in the future");
        }

        BigDecimal alreadyPaid = repaymentRepository.sumAmountPaidByInstallment(installment.getId());
        BigDecimal remaining = installment.getTotalAmount().subtract(alreadyPaid);
        if (request.getAmountPaid().compareTo(remaining) > 0) {
            throw new BadRequestException("Payment of " + request.getAmountPaid().toPlainString()
                    + " is more than the " + remaining.toPlainString() + " still due");
        }

        int daysLate = 0;
        if (request.getPaymentDate().isAfter(installment.getDueDate())) {
            daysLate = (int) ChronoUnit.DAYS.between(installment.getDueDate(), request.getPaymentDate());
        }
        boolean isPartial = request.getAmountPaid().compareTo(remaining) < 0;

        Repayment repayment = Repayment.builder()
                .installment(installment)
                .amountPaid(request.getAmountPaid())
                .paymentDate(request.getPaymentDate())
                .daysLate(daysLate)
                .isPartial(isPartial)
                .externalReferenceId(request.getExternalReferenceId())
                .build();

        // Flushed rather than saved so the UNIQUE constraint is checked
        // synchronously here, instead of being deferred to commit.
        repaymentRepository.saveAndFlush(repayment);

        BigDecimal newTotalPaid = alreadyPaid.add(request.getAmountPaid());
        if (newTotalPaid.compareTo(installment.getTotalAmount()) >= 0) {
            installment.setStatus(InstallmentStatus.PAID);
        } else if (newTotalPaid.compareTo(BigDecimal.ZERO) > 0) {
            installment.setStatus(InstallmentStatus.PARTIALLY_PAID);
        }
        installmentRepository.save(installment);

        return repayment;
    }

    @Transactional(readOnly = true)
    public List<RepaymentResponse> getLoanRepaymentHistory(Long loanId) {
        return repaymentRepository.findRepaymentHistoryByLoan(loanId).stream()
                .map(this::mapToResponse).toList();
    }

    private RepaymentResponse mapToResponse(Repayment r) {
        return RepaymentResponse.builder()
                .id(r.getId())
                .installmentId(r.getInstallment().getId())
                .installmentNumber(r.getInstallment().getInstallmentNumber())
                .amountPaid(r.getAmountPaid())
                .paymentDate(r.getPaymentDate())
                .daysLate(r.getDaysLate())
                .isPartial(r.getIsPartial())
                .createdAt(r.getCreatedAt())
                .build();
    }
}
