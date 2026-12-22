package com.sentrilend.repository;

import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.enums.InstallmentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;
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

    @Query("SELECT li FROM LoanInstallment li WHERE li.dueDate < :today AND li.status IN ('PENDING', 'PARTIALLY_PAID')")
    List<LoanInstallment> findOverdueInstallments(@Param("today") LocalDate today);

    @Query("SELECT li FROM LoanInstallment li WHERE li.loan.id = :loanId AND li.status = 'OVERDUE'")
    List<LoanInstallment> findOverdueByLoan(@Param("loanId") Long loanId);

    @Query("SELECT li FROM LoanInstallment li WHERE li.loan.id = :loanId AND li.status = :status")
    List<LoanInstallment> findByLoanIdAndStatus(@Param("loanId") Long loanId, @Param("status") InstallmentStatus status);

    @Query("SELECT COUNT(li) FROM LoanInstallment li WHERE li.loan.id = :loanId AND li.dueDate <= :asOf")
    Long countDueByLoan(@Param("loanId") Long loanId, @Param("asOf") LocalDate asOf);
}
