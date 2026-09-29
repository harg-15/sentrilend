package com.sentrilend.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "repayments")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Repayment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Excluded from toString: it's a lazy proxy, and Lombok's generated
    // toString would try to render it (recursing into LoanInstallment's own
    // toString, then Loan's, etc.) even outside an active Hibernate
    // session — throwing LazyInitializationException the moment anything
    // calls toString() on a detached Repayment (logging, a failed test
    // assertion's message, a debugger). Same reasoning applied to every
    // @ManyToOne/@OneToMany field across all entities in this package.
    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "installment_id", nullable = false)
    private LoanInstallment installment;

    @Column(name = "amount_paid", nullable = false, precision = 15, scale = 2)
    private BigDecimal amountPaid;

    @Column(name = "payment_date", nullable = false)
    private LocalDate paymentDate;

    @Column(name = "days_late")
    @Builder.Default
    private Integer daysLate = 0;

    @Column(name = "is_partial")
    @Builder.Default
    private Boolean isPartial = false;

    // Set only by recordRepaymentIdempotent (external, e.g. gateway-sourced
    // repayments) — null for manual entries via POST /api/repayments. See
    // V3__repayment_idempotency.sql for the uniqueness guarantee this backs.
    @Column(name = "external_reference_id")
    private String externalReferenceId;

    @Column(name = "created_at")
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}
