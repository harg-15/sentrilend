package com.sentrilend.repository;

import com.sentrilend.entity.Loan;
import com.sentrilend.enums.LoanStatus;
import com.sentrilend.enums.LoanType;
import com.sentrilend.enums.RiskTier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;

public interface LoanRepository extends JpaRepository<Loan, Long>, JpaSpecificationExecutor<Loan> {

    @EntityGraph(attributePaths = {"borrower", "assignedOfficer"})
    List<Loan> findByBorrowerId(Long borrowerId);

    boolean existsByBorrowerId(Long borrowerId);

    List<Loan> findByStatus(LoanStatus status);

    List<Loan> findByAssignedOfficerId(Long officerId);

    List<Loan> findByRiskTier(RiskTier riskTier);

    @Query("SELECT l FROM Loan l WHERE l.status = 'ACTIVE'")
    List<Loan> findAllActiveLoans();

    @Query("SELECT l.id FROM Loan l WHERE l.status = 'ACTIVE' ORDER BY l.id")
    List<Long> findActiveIds();

    /** Brings the borrower and officer along, instead of one query each per loan. */
    @Override
    @EntityGraph(attributePaths = {"borrower", "assignedOfficer"})
    Page<Loan> findAll(Specification<Loan> spec, Pageable pageable);

    @Query("SELECT COUNT(l) FROM Loan l WHERE l.status = 'ACTIVE'")
    long countActiveLoans();

    @Query("SELECT COUNT(l) FROM Loan l WHERE l.riskTier = :tier AND l.status = 'ACTIVE'")
    Long countByRiskTierAndStatusActive(@Param("tier") RiskTier tier);

    @Query("SELECT COALESCE(SUM(l.principal), 0) FROM Loan l WHERE l.loanType = :type AND l.status = 'ACTIVE'")
    BigDecimal sumPrincipalByLoanType(@Param("type") LoanType type);

    @Query("SELECT COALESCE(SUM(l.principal), 0) FROM Loan l WHERE l.status = 'ACTIVE'")
    BigDecimal sumTotalActivePrincipal();

    @Query("SELECT COALESCE(AVG(l.healthScore), 0) FROM Loan l WHERE l.status = 'ACTIVE'")
    Double avgHealthScore();
}
