package com.sentrilend.service;

import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.dto.response.RepaymentResponse;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.Repayment;
import com.sentrilend.enums.InstallmentStatus;
import com.sentrilend.exception.BadRequestException;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.lock.DistributedLockService;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.repository.RepaymentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class RepaymentService {

    private final RepaymentRepository repaymentRepository;
    private final LoanInstallmentRepository installmentRepository;
    private final PlatformTransactionManager transactionManager;
    private final DistributedLockService distributedLockService;

    @Transactional
    public RepaymentResponse recordRepayment(RepaymentRequest request) {
        LoanInstallment installment = installmentRepository.findById(request.getInstallmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Installment not found: " + request.getInstallmentId()));

        if (installment.getStatus() == InstallmentStatus.PAID) {
            throw new BadRequestException("Installment is already fully paid");
        }

        BigDecimal alreadyPaid = repaymentRepository.sumAmountPaidByInstallment(installment.getId());
        BigDecimal remaining = installment.getTotalAmount().subtract(alreadyPaid);

        if (request.getAmountPaid().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Payment amount must be positive");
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
                .build();

        repaymentRepository.save(repayment);

        // Update installment status
        BigDecimal newTotalPaid = alreadyPaid.add(request.getAmountPaid());
        if (newTotalPaid.compareTo(installment.getTotalAmount()) >= 0) {
            installment.setStatus(InstallmentStatus.PAID);
        } else if (newTotalPaid.compareTo(BigDecimal.ZERO) > 0) {
            installment.setStatus(InstallmentStatus.PARTIALLY_PAID);
        }
        installmentRepository.save(installment);

        return mapToResponse(repayment);
    }

    /**
     * Idempotent counterpart to {@link #recordRepayment}, for callers where
     * the same real-world event can arrive more than once (a gateway webhook
     * retry, a re-uploaded settlement file). Correctness rests on two
     * layers: a pre-check read for the cheap non-concurrent case, and the
     * {@code UNIQUE(installment_id, external_reference_id)} constraint from
     * {@code V3__repayment_idempotency.sql} as the actual guarantee under
     * concurrency. {@code saveAndFlush} is used deliberately so the
     * constraint violation surfaces inside this method instead of at
     * transaction commit, where it couldn't be caught and resolved here.
     * <p>
     * Not a single {@code @Transactional} method: on Postgres, a failed
     * statement aborts the entire transaction, so the fallback lookup after
     * a conflict must run on a fresh connection, not the one that just
     * failed. {@link TransactionTemplate} scopes the insert-and-update to
     * its own transaction for that reason.
     * <p>
     * A Redis lock on the fingerprint is tried first as a fast-path
     * optimization — under contention it lets the losing caller find out
     * from Redis instead of racing an INSERT it's going to lose anyway. The
     * database constraint above remains the actual correctness guarantee
     * whether or not the lock is available.
     */
    public RepaymentResponse recordRepaymentIdempotent(RepaymentRequest request) {
        if (request.getExternalReferenceId() == null || request.getExternalReferenceId().isBlank()) {
            throw new BadRequestException("externalReferenceId is required for idempotent repayment recording");
        }

        Optional<Repayment> alreadyProcessed = repaymentRepository.findByInstallmentIdAndExternalReferenceId(
                request.getInstallmentId(), request.getExternalReferenceId());
        if (alreadyProcessed.isPresent()) {
            return mapToResponse(alreadyProcessed.get());
        }

        String lockKey = "repayment:" + request.getInstallmentId() + ":" + request.getExternalReferenceId();
        boolean locked = distributedLockService.tryLock(lockKey, 200, 5000);
        if (!locked) {
            // Another caller holds the lock for this event. Check what they
            // wrote instead of racing an INSERT against Postgres.
            Optional<Repayment> winner = repaymentRepository.findByInstallmentIdAndExternalReferenceId(
                    request.getInstallmentId(), request.getExternalReferenceId());
            if (winner.isPresent()) {
                return mapToResponse(winner.get());
            }
            // Not committed yet — fall through to the DB-backed path below;
            // the UNIQUE constraint still protects against a duplicate.
        }
        try {
            try {
                Repayment saved = new TransactionTemplate(transactionManager)
                        .execute(status -> insertRepaymentAndUpdateInstallment(request));
                return mapToResponse(saved);
            } catch (DataIntegrityViolationException lostTheRace) {
                return repaymentRepository.findByInstallmentIdAndExternalReferenceId(
                                request.getInstallmentId(), request.getExternalReferenceId())
                        .map(this::mapToResponse)
                        .orElseThrow(() -> lostTheRace);
            }
        } finally {
            if (locked) {
                distributedLockService.unlock(lockKey);
            }
        }
    }

    private Repayment insertRepaymentAndUpdateInstallment(RepaymentRequest request) {
        LoanInstallment installment = installmentRepository.findById(request.getInstallmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Installment not found: " + request.getInstallmentId()));

        if (installment.getStatus() == InstallmentStatus.PAID) {
            throw new BadRequestException("Installment is already fully paid");
        }
        if (request.getAmountPaid().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Payment amount must be positive");
        }

        BigDecimal alreadyPaid = repaymentRepository.sumAmountPaidByInstallment(installment.getId());
        BigDecimal remaining = installment.getTotalAmount().subtract(alreadyPaid);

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
