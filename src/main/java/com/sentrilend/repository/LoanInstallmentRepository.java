package com.sentrilend.repository;

import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface LoanInstallmentRepository extends JpaRepository<LoanInstallment, Long> {

    /**
     * Locks the installment row until the transaction ends (SELECT ... FOR
     * UPDATE), so two payments for one installment are added up one after the
     * other instead of each missing the other's amount.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT li FROM LoanInstallment li WHERE li.id = :id")
    Optional<LoanInstallment> findByIdForUpdate(@Param("id") Long id);

    List<LoanInstallment> findByLoanIdOrderByInstallmentNumber(Long loanId);

    @Query("SELECT li FROM LoanInstallment li WHERE li.loan.id = :loanId AND li.status IN ('PENDING', 'OVERDUE', 'PARTIALLY_PAID') ORDER BY li.installmentNumber")
    List<LoanInstallment> findPendingInstallments(@Param("loanId") Long loanId);

    /** A loan's schedule with its payments, in one query. */
    @Query("SELECT DISTINCT li FROM LoanInstallment li LEFT JOIN FETCH li.repayments WHERE li.loan.id = :loanId ORDER BY li.installmentNumber")
    List<LoanInstallment> findWithRepayments(@Param("loanId") Long loanId);

    /**
     * Marks everything past its due date as OVERDUE. The status is checked by
     * the UPDATE itself: if a payment is being saved at the same moment,
     * Postgres waits for it, looks at the row again and leaves it PAID.
     */
    @Transactional
    @Modifying
    @Query("UPDATE LoanInstallment li SET li.status = 'OVERDUE' WHERE li.dueDate < :today AND li.status = 'PENDING'")
    int markOverdue(@Param("today") LocalDate today);

    interface Emi {
        Long getLoanId();
        BigDecimal getAmount();
    }

    /** The monthly installment of many loans at once. */
    @Query("SELECT li.loan.id AS loanId, li.totalAmount AS amount FROM LoanInstallment li WHERE li.installmentNumber = 1 AND li.loan.id IN :loanIds")
    List<Emi> findEmis(@Param("loanIds") Collection<Long> loanIds);

    @Query("SELECT li FROM LoanInstallment li WHERE li.loan.id = :loanId AND li.status = 'OVERDUE'")
    List<LoanInstallment> findOverdueByLoan(@Param("loanId") Long loanId);

    @Query("SELECT li FROM LoanInstallment li WHERE li.loan.id = :loanId AND li.status = :status")
    List<LoanInstallment> findByLoanIdAndStatus(@Param("loanId") Long loanId, @Param("status") InstallmentStatus status);

    @Query("SELECT COUNT(li) FROM LoanInstallment li WHERE li.loan.id = :loanId AND li.dueDate <= :asOf")
    Long countDueByLoan(@Param("loanId") Long loanId, @Param("asOf") LocalDate asOf);
}
