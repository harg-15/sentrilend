package com.sentrilend.scoring;

import com.sentrilend.entity.Loan;
import com.sentrilend.enums.LoanStatus;
import com.sentrilend.enums.RiskTier;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure unit tests: the engine's combination math, with hand-controlled fake
 * strategies (no Spring context, no real strategy implementations) so the
 * weighting formula itself is verified in isolation. See
 * scoring/strategies/*Test.java for each real strategy's own logic, and
 * ARCHITECTURE.md §4 for the worked numeric example this mirrors.
 */
class ScoringEngineTest {

    private static ScoringStrategy fixedScore(double score, double weight) {
        return new ScoringStrategy() {
            @Override
            public double computeScore(Loan loan, List<com.sentrilend.entity.LoanInstallment> installments,
                                        List<com.sentrilend.entity.Repayment> repayments) {
                return score;
            }

            @Override
            public double getWeight() {
                return weight;
            }

            @Override
            public String getName() {
                return "fixed-" + score;
            }
        };
    }

    private static Loan anyLoan() {
        return Loan.builder()
                .principal(BigDecimal.valueOf(100000))
                .interestRate(BigDecimal.valueOf(10.0))
                .tenureMonths(12)
                .disbursementDate(LocalDate.now().minusMonths(3))
                .status(LoanStatus.ACTIVE)
                .build();
    }

    @Test
    void noInstallments_scoresPerfect100Regardless() {
        ScoringEngine engine = new ScoringEngine(List.of(fixedScore(0, 100)));
        int score = engine.computeHealthScore(anyLoan(), List.of(), List.of());
        assertThat(score).isEqualTo(100);
    }

    @Test
    void combinesMultipleStrategiesByWeightedAverage() {
        // (90*35 + 70*30 + 90*20 + 100*15) / 100 = (3150+2100+1800+1500)/100 = 85.5 -> rounds to 86
        ScoringEngine engine = new ScoringEngine(List.of(
                fixedScore(90, 35),
                fixedScore(70, 30),
                fixedScore(90, 20),
                fixedScore(100, 15)
        ));

        int score = engine.computeHealthScore(anyLoan(),
                List.of(mock1Installment()), List.of());

        assertThat(score).isEqualTo(86);
    }

    @Test
    void resultIsClampedToZeroAndHundredEvenIfAStrategyMisbehaves() {
        ScoringEngine highEngine = new ScoringEngine(List.of(fixedScore(500, 1)));
        assertThat(highEngine.computeHealthScore(anyLoan(), List.of(mock1Installment()), List.of()))
                .isEqualTo(100);

        ScoringEngine lowEngine = new ScoringEngine(List.of(fixedScore(-500, 1)));
        assertThat(lowEngine.computeHealthScore(anyLoan(), List.of(mock1Installment()), List.of()))
                .isEqualTo(0);
    }

    @Test
    void classifyRiskTier_appliesCutoffsInclusively() {
        ScoringEngine engine = new ScoringEngine(List.of());
        assertThat(engine.classifyRiskTier(100)).isEqualTo(RiskTier.STANDARD);
        assertThat(engine.classifyRiskTier(80)).isEqualTo(RiskTier.STANDARD);
        assertThat(engine.classifyRiskTier(79)).isEqualTo(RiskTier.WATCH);
        assertThat(engine.classifyRiskTier(60)).isEqualTo(RiskTier.WATCH);
        assertThat(engine.classifyRiskTier(59)).isEqualTo(RiskTier.STRESS);
        assertThat(engine.classifyRiskTier(40)).isEqualTo(RiskTier.STRESS);
        assertThat(engine.classifyRiskTier(39)).isEqualTo(RiskTier.NPA);
        assertThat(engine.classifyRiskTier(0)).isEqualTo(RiskTier.NPA);
    }

    private static com.sentrilend.entity.LoanInstallment mock1Installment() {
        return com.sentrilend.entity.LoanInstallment.builder()
                .installmentNumber(1)
                .dueDate(LocalDate.now().minusDays(1))
                .principalComponent(BigDecimal.TEN)
                .interestComponent(BigDecimal.ONE)
                .totalAmount(BigDecimal.valueOf(11))
                .build();
    }
}
