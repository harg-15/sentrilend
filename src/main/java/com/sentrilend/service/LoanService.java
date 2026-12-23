package com.sentrilend.service;

import com.sentrilend.dto.request.LoanRequest;
import com.sentrilend.dto.response.InstallmentResponse;
import com.sentrilend.dto.response.LoanResponse;
import com.sentrilend.entity.*;
import com.sentrilend.enums.LoanStatus;
import com.sentrilend.enums.LoanType;
import com.sentrilend.enums.RiskTier;
import com.sentrilend.exception.ResourceNotFoundException;
import com.sentrilend.repository.*;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LoanService {

    /** 34 digits while calculating; money is rounded to 2 decimals only at the end. */
    private static final MathContext PRECISION = MathContext.DECIMAL128;

    private final LoanRepository loanRepository;
    private final BorrowerRepository borrowerRepository;
    private final UserRepository userRepository;
    private final LoanInstallmentRepository installmentRepository;
    private final RepaymentRepository repaymentRepository;

    @Transactional
    public LoanResponse createLoan(LoanRequest request) {
        Borrower borrower = borrowerRepository.findById(request.getBorrowerId())
                .orElseThrow(() -> new ResourceNotFoundException("Borrower not found: " + request.getBorrowerId()));

        User officer = null;
        if (request.getAssignedOfficerId() != null) {
            officer = userRepository.findById(request.getAssignedOfficerId())
                    .orElseThrow(() -> new ResourceNotFoundException("Officer not found: " + request.getAssignedOfficerId()));
        }

        Loan loan = Loan.builder()
                .borrower(borrower)
                .loanType(request.getLoanType())
                .principal(request.getPrincipal())
                .interestRate(request.getInterestRate())
                .tenureMonths(request.getTenureMonths())
                .disbursementDate(request.getDisbursementDate())
                .collateralDetails(request.getCollateralDetails())
                .assignedOfficer(officer)
                .build();

        loanRepository.save(loan);
        generateInstallmentSchedule(loan);

        return mapToResponse(loan);
    }

    private void generateInstallmentSchedule(Loan loan) {
        BigDecimal principal = loan.getPrincipal();
        int months = loan.getTenureMonths();

        BigDecimal monthlyRate = loan.getInterestRate().divide(BigDecimal.valueOf(1200), PRECISION);

        // EMI = P * r * (1+r)^n / ((1+r)^n - 1)
        BigDecimal emi;
        if (monthlyRate.signum() == 0) {
            emi = principal.divide(BigDecimal.valueOf(months), 2, RoundingMode.HALF_UP);
        } else {
            BigDecimal factor = BigDecimal.ONE.add(monthlyRate).pow(months, PRECISION);
            emi = principal.multiply(monthlyRate).multiply(factor)
                    .divide(factor.subtract(BigDecimal.ONE), PRECISION)
                    .setScale(2, RoundingMode.HALF_UP);
        }

        BigDecimal outstandingPrincipal = principal;
        LocalDate dueDate = loan.getDisbursementDate().plusMonths(1);

        List<LoanInstallment> installments = new ArrayList<>();
        for (int i = 1; i <= months; i++) {
            BigDecimal interestComponent = outstandingPrincipal
                    .multiply(monthlyRate)
                    .setScale(2, RoundingMode.HALF_UP);

            BigDecimal principalComponent;
            if (i == months) {
                // Last installment: pay remaining principal
                principalComponent = outstandingPrincipal;
            } else {
                principalComponent = emi.subtract(interestComponent);
            }

            BigDecimal totalAmount = principalComponent.add(interestComponent);

            LoanInstallment installment = LoanInstallment.builder()
                    .loan(loan)
                    .installmentNumber(i)
                    .dueDate(dueDate)
                    .principalComponent(principalComponent)
                    .interestComponent(interestComponent)
                    .totalAmount(totalAmount)
                    .build();

            installments.add(installment);
            outstandingPrincipal = outstandingPrincipal.subtract(principalComponent);
            dueDate = dueDate.plusMonths(1);
        }

        installmentRepository.saveAll(installments);
        loan.setInstallments(installments);
    }

    @Transactional(readOnly = true)
    public LoanResponse getLoanById(Long id) {
        Loan loan = loanRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Loan not found: " + id));
        return mapToResponse(loan);
    }

    @Transactional(readOnly = true)
    public List<LoanResponse> getLoansByBorrower(Long borrowerId) {
        if (!borrowerRepository.existsById(borrowerId)) {
            throw new ResourceNotFoundException("Borrower not found: " + borrowerId);
        }
        List<Loan> loans = loanRepository.findByBorrowerId(borrowerId);
        Map<Long, BigDecimal> emis = emisOf(loans);
        return loans.stream()
                .map(loan -> mapToResponse(loan, emis.getOrDefault(loan.getId(), BigDecimal.ZERO))).toList();
    }

    @Transactional(readOnly = true)
    public Page<LoanResponse> getLoansWithFilters(LoanType type, LoanStatus status, RiskTier riskTier, Long officerId, Pageable pageable) {
        Specification<Loan> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (type != null) predicates.add(cb.equal(root.get("loanType"), type));
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (riskTier != null) predicates.add(cb.equal(root.get("riskTier"), riskTier));
            if (officerId != null) predicates.add(cb.equal(root.get("assignedOfficer").get("id"), officerId));
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<Loan> loans = loanRepository.findAll(spec, pageable);
        Map<Long, BigDecimal> emis = emisOf(loans.getContent());
        return loans.map(loan -> mapToResponse(loan, emis.getOrDefault(loan.getId(), BigDecimal.ZERO)));
    }

    @Transactional(readOnly = true)
    public List<InstallmentResponse> getLoanInstallments(Long loanId) {
        if (!loanRepository.existsById(loanId)) {
            throw new ResourceNotFoundException("Loan not found: " + loanId);
        }
        Map<Long, BigDecimal> paid = repaymentRepository.sumPaidByLoan(loanId).stream()
                .collect(Collectors.toMap(RepaymentRepository.Paid::getInstallmentId, RepaymentRepository.Paid::getTotal));
        return installmentRepository.findByLoanIdOrderByInstallmentNumber(loanId).stream()
                .map(inst -> {
                    BigDecimal totalPaid = paid.getOrDefault(inst.getId(), BigDecimal.ZERO);
                    return InstallmentResponse.builder()
                            .id(inst.getId())
                            .loanId(loanId)
                            .installmentNumber(inst.getInstallmentNumber())
                            .dueDate(inst.getDueDate())
                            .principalComponent(inst.getPrincipalComponent())
                            .interestComponent(inst.getInterestComponent())
                            .totalAmount(inst.getTotalAmount())
                            .status(inst.getStatus())
                            .totalPaid(totalPaid)
                            .build();
                }).toList();
    }

    private LoanResponse mapToResponse(Loan loan) {
        BigDecimal emi = BigDecimal.ZERO;
        if (loan.getInstallments() != null && !loan.getInstallments().isEmpty()) {
            emi = loan.getInstallments().get(0).getTotalAmount();
        }
        return mapToResponse(loan, emi);
    }

    /** One query for all the loans, instead of loading every loan's whole schedule. */
    private Map<Long, BigDecimal> emisOf(List<Loan> loans) {
        return installmentRepository.findEmis(loans.stream().map(Loan::getId).toList()).stream()
                .collect(Collectors.toMap(LoanInstallmentRepository.Emi::getLoanId, LoanInstallmentRepository.Emi::getAmount));
    }

    private LoanResponse mapToResponse(Loan loan, BigDecimal emi) {
        return LoanResponse.builder()
                .id(loan.getId())
                .borrowerId(loan.getBorrower().getId())
                .borrowerName(loan.getBorrower().getFullName())
                .loanType(loan.getLoanType())
                .principal(loan.getPrincipal())
                .interestRate(loan.getInterestRate())
                .tenureMonths(loan.getTenureMonths())
                .disbursementDate(loan.getDisbursementDate())
                .status(loan.getStatus())
                .riskTier(loan.getRiskTier())
                .healthScore(loan.getHealthScore())
                .collateralDetails(loan.getCollateralDetails())
                .assignedOfficerUsername(loan.getAssignedOfficer() != null ? loan.getAssignedOfficer().getUsername() : null)
                .emiAmount(emi)
                .createdAt(loan.getCreatedAt())
                .build();
    }
}

