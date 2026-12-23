package com.sentrilend.demo;

import com.sentrilend.dto.request.LoanRequest;
import com.sentrilend.dto.request.RepaymentRequest;
import com.sentrilend.entity.Borrower;
import com.sentrilend.entity.Loan;
import com.sentrilend.entity.LoanInstallment;
import com.sentrilend.entity.PortfolioSnapshot;
import com.sentrilend.entity.User;
import com.sentrilend.enums.LoanType;
import com.sentrilend.enums.Role;
import com.sentrilend.repository.BorrowerRepository;
import com.sentrilend.repository.LoanInstallmentRepository;
import com.sentrilend.repository.LoanRepository;
import com.sentrilend.repository.PortfolioSnapshotRepository;
import com.sentrilend.repository.RepaymentRepository;
import com.sentrilend.repository.UserRepository;
import com.sentrilend.scheduler.PortfolioSnapshotScheduler;
import com.sentrilend.scheduler.ScoringScheduler;
import com.sentrilend.service.LoanService;
import com.sentrilend.service.RepaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

/**
 * Data for the public demo; does nothing unless {@code demo.enabled=true}.
 * Every person and number here is made up. Loans and payments go through the
 * same services the API uses, so schedules, scores and alerts are computed by
 * the real code, not written in by hand.
 * <p>
 * Free hosting puts the app to sleep, so the 1 AM jobs often don't run. This
 * also runs them at startup when today's snapshot is missing.
 */
@Component
@ConditionalOnProperty(name = "demo.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class DemoDataSeeder implements ApplicationRunner {

    // Shown on the login page on purpose: these are public demo logins.
    static final String OFFICER = "demo_officer";
    static final String ANALYST = "demo_analyst";
    static final String PASSWORD = "sentrilend-demo";

    private static final String[] NAMES = {
            "Aarav Mehta", "Diya Nair", "Kabir Sethi", "Ananya Rao", "Rohan Kulkarni", "Ishita Bose",
            "Vivaan Joshi", "Meera Pillai", "Arjun Chawla", "Sara Fernandes", "Dev Malhotra", "Tara Menon",
            "Nikhil Desai", "Pooja Iyer", "Yash Agarwal", "Ritika Sen", "Karan Bhatia", "Neha Reddy",
            "Aditya Ghosh", "Simran Kaur", "Manav Shah", "Leela Thomas", "Omkar Patil", "Zoya Khan"};
    // How many of the latest installments each borrower has missed.
    private static final int[] MISSED = {0, 0, 1, 0, 0, 4, 0, 0, 2, 0, 0, 0, 3, 0, 0, 1, 0, 0, 0, 2, 0, 0, 5, 0};

    private static final int HISTORY_DAYS = 29;

    private final UserRepository userRepository;
    private final BorrowerRepository borrowerRepository;
    private final LoanRepository loanRepository;
    private final LoanInstallmentRepository installmentRepository;
    private final PortfolioSnapshotRepository snapshotRepository;
    private final RepaymentRepository repaymentRepository;
    private final LoanService loanService;
    private final RepaymentService repaymentService;
    private final ScoringScheduler scoringScheduler;
    private final PortfolioSnapshotScheduler snapshotScheduler;
    private final PasswordEncoder passwordEncoder;
    private final PlatformTransactionManager transactionManager;

    @Override
    public void run(ApplicationArguments args) {
        LocalDate today = LocalDate.now();
        boolean firstRun = !userRepository.existsByUsername(OFFICER);
        if (firstRun) {
            // One transaction: a half-seeded demo can never be left behind.
            new TransactionTemplate(transactionManager).executeWithoutResult(s -> seed(today));
            log.info("Demo data created");
        }
        if (!snapshotRepository.existsBySnapshotDate(today)) {
            // Not on the first run: nothing is scored yet, so the loans meant
            // to be behind still look healthy.
            if (!firstRun) {
                keepDemoLoansPaid();
            }
            scoringScheduler.runNightlyScoring();
            snapshotScheduler.takePortfolioSnapshot();
        }
    }

    private void seed(LocalDate today) {
        User officer = createUser(OFFICER, Role.LOAN_OFFICER);
        createUser(ANALYST, Role.RISK_ANALYST);

        for (int i = 0; i < NAMES.length; i++) {
            Borrower borrower = borrowerRepository.save(Borrower.builder()
                    .fullName(NAMES[i])
                    .email("borrower" + (i + 1) + "@example.com")
                    .phone("00000000%02d".formatted(i + 1))
                    .panNumber("DEMO%06d".formatted(i + 1))
                    .address("Demo address " + (i + 1))
                    .dateOfBirth(LocalDate.of(1980 + i % 18, 1 + i % 12, 1 + i))
                    .annualIncome(BigDecimal.valueOf(480_000 + i * 55_000))
                    .employmentType(i % 3 == 0 ? "SELF_EMPLOYED" : "SALARIED")
                    .build());

            LoanType type = LoanType.values()[i % 3];
            LoanRequest request = new LoanRequest();
            request.setBorrowerId(borrower.getId());
            request.setLoanType(type);
            request.setPrincipal(BigDecimal.valueOf(switch (type) {
                case HOME_LOAN -> 2_400_000L + i * 90_000L;
                case VEHICLE_LOAN -> 650_000L + i * 15_000L;
                case PERSONAL_LOAN -> 180_000L + i * 12_000L;
            }));
            request.setInterestRate(switch (type) {
                case HOME_LOAN -> new BigDecimal("8.6");
                case VEHICLE_LOAN -> new BigDecimal("9.75");
                case PERSONAL_LOAN -> new BigDecimal("13.5");
            });
            request.setTenureMonths(type == LoanType.HOME_LOAN ? 60 : 36);
            request.setDisbursementDate(today.minusMonths(7 + i % 5).minusDays(i % 20));
            request.setAssignedOfficerId(officer.getId());
            Long loanId = loanService.createLoan(request).getId();

            List<LoanInstallment> due = installmentRepository.findByLoanIdOrderByInstallmentNumber(loanId).stream()
                    .filter(inst -> inst.getDueDate().isBefore(today)).toList();
            for (int n = 0; n < due.size() - MISSED[i]; n++) {
                // Borrowers with misses were already paying late before that.
                pay(due.get(n), MISSED[i] > 0 && n % 2 == 1 ? 6 : 0, today);
            }
        }
        seedHistory(today);
    }

    /**
     * Nobody is really paying these loans, so without this every one would slowly
     * default. Each borrower stays exactly as far behind as {@link #MISSED} says.
     * Runs before the nightly scoring, and at startup if the app slept through it.
     */
    @Scheduled(cron = "0 30 0 * * *")
    public void keepDemoLoansPaid() {
        LocalDate today = LocalDate.now();
        new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
            for (Loan loan : loanRepository.findAllActiveLoans()) {
                int borrower = Arrays.asList(NAMES).indexOf(loan.getBorrower().getFullName());
                int missed = borrower < 0 ? 0 : MISSED[borrower];
                List<LoanInstallment> unpaid = installmentRepository.findPendingInstallments(loan.getId()).stream()
                        .filter(inst -> inst.getDueDate().isBefore(today)).toList();
                for (int n = 0; n < unpaid.size() - missed; n++) {
                    // Those behind also pay late, or their scores would slowly recover.
                    boolean late = missed > 1 || missed == 1 && unpaid.get(n).getInstallmentNumber() % 2 == 0;
                    pay(unpaid.get(n), late ? 6 : 0, today);
                }
            }
        });
    }

    private void pay(LoanInstallment installment, int daysLate, LocalDate today) {
        LocalDate paidOn = installment.getDueDate().plusDays(daysLate);
        RepaymentRequest payment = new RepaymentRequest();
        payment.setInstallmentId(installment.getId());
        payment.setAmountPaid(installment.getTotalAmount()
                .subtract(repaymentRepository.sumAmountPaidByInstallment(installment.getId())).max(BigDecimal.ONE));
        payment.setPaymentDate(paidOn.isAfter(today) ? today : paidOn);
        payment.setExternalReferenceId("demo-" + installment.getId());
        repaymentService.recordRepaymentIdempotent(payment);
    }

    private User createUser(String username, Role role) {
        return userRepository.save(User.builder()
                .username(username)
                .email(username + "@example.com")
                .password(passwordEncoder.encode(PASSWORD))
                .role(role)
                .build());
    }

    /** Made-up past snapshots so the trend chart has something to show on day one. */
    private void seedHistory(LocalDate today) {
        BigDecimal home = loanRepository.sumPrincipalByLoanType(LoanType.HOME_LOAN);
        BigDecimal personal = loanRepository.sumPrincipalByLoanType(LoanType.PERSONAL_LOAN);
        BigDecimal vehicle = loanRepository.sumPrincipalByLoanType(LoanType.VEHICLE_LOAN);
        for (int daysAgo = HISTORY_DAYS; daysAgo >= 1; daysAgo--) {
            BigDecimal scale = BigDecimal.valueOf(1 - daysAgo * 0.004);
            long npa = daysAgo > 18 ? 2 : 3;
            snapshotRepository.save(PortfolioSnapshot.builder()
                    .snapshotDate(today.minusDays(daysAgo))
                    .totalActiveLoans((long) NAMES.length)
                    .npaLoans(npa).npaCount(npa)
                    .npaRate(npa * 100.0 / NAMES.length)
                    .stressCount(2L).watchCount(2L)
                    .standardCount(NAMES.length - 4 - npa)
                    .avgHealthScore(89.5 - (HISTORY_DAYS - daysAgo) * 0.2 + (daysAgo % 4) * 0.3)
                    .homeLoansExposure(scaled(home, scale))
                    .personalLoansExposure(scaled(personal, scale))
                    .vehicleLoansExposure(scaled(vehicle, scale))
                    .totalExposure(scaled(home.add(personal).add(vehicle), scale))
                    .build());
        }
    }

    private static BigDecimal scaled(BigDecimal amount, BigDecimal scale) {
        return amount.multiply(scale).setScale(2, RoundingMode.HALF_UP);
    }
}
