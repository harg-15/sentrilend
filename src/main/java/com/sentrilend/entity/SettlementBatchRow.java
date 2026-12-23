package com.sentrilend.entity;

import com.sentrilend.enums.SettlementRowStatus;
import jakarta.persistence.*;
import lombok.*;

/** One line of an uploaded settlement file, and what happened to it. */
@Entity
@Table(name = "settlement_batch_rows",
        uniqueConstraints = @UniqueConstraint(columnNames = {"batch_id", "row_number"}))
@Getter
@Setter
@ToString
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SettlementBatchRow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_id", nullable = false)
    private Long batchId;

    @Column(name = "row_number", nullable = false)
    private Integer rowNumber;

    @Column(name = "raw_line", nullable = false, columnDefinition = "TEXT")
    private String rawLine;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private SettlementRowStatus status = SettlementRowStatus.PENDING;

    // Tries that ended in a temporary database error; see V6.
    @Column(nullable = false)
    @Builder.Default
    private Integer attempts = 0;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;
}
