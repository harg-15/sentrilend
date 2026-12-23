package com.sentrilend.repository;

import com.sentrilend.entity.RiskAlert;
import com.sentrilend.enums.AlertStatus;
import com.sentrilend.enums.RiskTier;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface RiskAlertRepository extends JpaRepository<RiskAlert, Long> {

    // The lists show the borrower and officer, so those come in the same query.
    @EntityGraph(attributePaths = {"loan.borrower", "assignedOfficer"})
    List<RiskAlert> findByAssignedOfficerId(Long officerId);

    List<RiskAlert> findByLoanId(Long loanId);

    @EntityGraph(attributePaths = {"loan.borrower", "assignedOfficer"})
    List<RiskAlert> findByStatus(AlertStatus status);

    @EntityGraph(attributePaths = {"loan.borrower", "assignedOfficer"})
    @Query("SELECT ra FROM RiskAlert ra WHERE ra.assignedOfficer.id = :officerId AND ra.status = 'OPEN'")
    List<RiskAlert> findOpenAlertsByOfficer(@Param("officerId") Long officerId);

    @EntityGraph(attributePaths = {"loan.borrower", "assignedOfficer"})
    @Query("SELECT ra FROM RiskAlert ra WHERE ra.loan.id = :loanId ORDER BY ra.alertDate DESC")
    List<RiskAlert> findLatestAlertsByLoan(@Param("loanId") Long loanId);

    boolean existsByLoanIdAndNewTier(Long loanId, RiskTier newTier);
}
