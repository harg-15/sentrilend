package com.sentrilend.repository;

import com.sentrilend.entity.Repayment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RepaymentRepository extends JpaRepository<Repayment, Long> {

    List<Repayment> findByInstallmentId(Long installmentId);

    // JOIN FETCH deliberately, not the default lazy association: the
    // idempotency fallback lookup in RepaymentService runs after its own
    // transaction has closed, and maps the result through a method that
    // touches installment.installmentNumber. Without eager fetching that
    // throws LazyInitializationException outside an active session.
    @Query("SELECT r FROM Repayment r JOIN FETCH r.installment WHERE r.installment.id = :installmentId AND r.externalReferenceId = :externalReferenceId")
    Optional<Repayment> findByInstallmentIdAndExternalReferenceId(@Param("installmentId") Long installmentId,
                                                                    @Param("externalReferenceId") String externalReferenceId);

    @Query("SELECT r FROM Repayment r WHERE r.installment.loan.id = :loanId ORDER BY r.paymentDate DESC")
    List<Repayment> findRepaymentHistoryByLoan(@Param("loanId") Long loanId);

    @Query("SELECT COALESCE(SUM(r.amountPaid), 0) FROM Repayment r WHERE r.installment.id = :installmentId")
    java.math.BigDecimal sumAmountPaidByInstallment(@Param("installmentId") Long installmentId);

    interface Paid {
        Long getInstallmentId();
        java.math.BigDecimal getTotal();
    }

    /** What was paid on each installment of a loan; unpaid ones are missing. */
    @Query("SELECT r.installment.id AS installmentId, SUM(r.amountPaid) AS total FROM Repayment r WHERE r.installment.loan.id = :loanId GROUP BY r.installment.id")
    List<Paid> sumPaidByLoan(@Param("loanId") Long loanId);
}
