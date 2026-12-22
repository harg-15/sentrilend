package com.sentrilend.ingestion;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * Deliberately minimal, dependency-free CSV parsing (no OpenCSV/Commons
 * CSV) — the format is fixed and simple (4 plain columns, no embedded
 * commas or quoting needed for this domain), so a real CSV library would
 * be unused surface area, not a simplification.
 *
 * Expected format, one row per settled repayment:
 *   externalTransactionId,installmentId,amountPaid,paymentDate
 *   gw-txn-00001,42,10000.00,2026-01-25
 */
@Component
public class CsvSettlementParser {

    private static final String EXPECTED_HEADER = "externaltransactionid,installmentid,amountpaid,paymentdate";

    private static final Pattern AMOUNT = Pattern.compile("\\d{1,13}(\\.\\d{1,2})?");

    public boolean isHeaderLine(String line) {
        return line != null && line.trim().toLowerCase().replace(" ", "").equals(EXPECTED_HEADER);
    }

    /**
     * @throws IllegalArgumentException with a human-readable reason on any
     * malformed row — caught per-row by SettlementIngestionService, which
     * marks the row FAILED and continues the batch,
     * rather than failing the whole upload over one bad line.
     */
    public SettlementRow parseLine(String line) {
        String[] fields = line.split(",", -1);
        if (fields.length != 4) {
            throw new IllegalArgumentException(
                    "Expected 4 columns (externalTransactionId,installmentId,amountPaid,paymentDate), found " + fields.length);
        }

        String externalTransactionId = fields[0].trim();
        if (externalTransactionId.isEmpty()) {
            throw new IllegalArgumentException("externalTransactionId is required");
        }

        if (externalTransactionId.length() > 255) {
            throw new IllegalArgumentException("externalTransactionId is longer than 255 characters");
        }

        Long installmentId;
        try {
            installmentId = Long.parseLong(fields[1].trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("installmentId must be a whole number, got: '" + fields[1] + "'");
        }

        // Checked as text first: BigDecimal also accepts "1e999999999", and
        // arithmetic on a number that size would tie up the server.
        if (!AMOUNT.matcher(fields[2].trim()).matches()) {
            throw new IllegalArgumentException("amountPaid must be a decimal number like 1500.00, got: '" + fields[2] + "'");
        }
        BigDecimal amountPaid = new BigDecimal(fields[2].trim());

        LocalDate paymentDate;
        try {
            paymentDate = LocalDate.parse(fields[3].trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("paymentDate must be ISO format yyyy-MM-dd, got: '" + fields[3] + "'");
        }

        return new SettlementRow(externalTransactionId, installmentId, amountPaid, paymentDate);
    }
}
