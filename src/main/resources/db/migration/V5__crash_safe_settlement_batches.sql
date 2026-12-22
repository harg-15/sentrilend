-- Every row of an uploaded settlement file is saved before any of it is
-- processed, so a crash halfway through loses nothing: the rows still marked
-- PENDING are exactly the work that is left.
CREATE TABLE settlement_batch_rows (
    id             BIGSERIAL PRIMARY KEY,
    batch_id       BIGINT      NOT NULL REFERENCES settlement_batches(id),
    row_number     INTEGER     NOT NULL,
    raw_line       TEXT        NOT NULL,
    status         VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    error_message  VARCHAR(1000),
    CONSTRAINT uq_settlement_batch_row UNIQUE (batch_id, row_number)
);

CREATE INDEX idx_settlement_batch_rows_batch_status ON settlement_batch_rows(batch_id, status);

-- A lease: the worker processing a batch owns it until lease_until and keeps
-- extending that while it works. If the worker dies, the lease runs out and
-- any instance may pick the batch up again.
ALTER TABLE settlement_batches ADD COLUMN lease_owner VARCHAR(36);
ALTER TABLE settlement_batches ADD COLUMN lease_until TIMESTAMP;

-- Failed rows now live in settlement_batch_rows with everything else.
INSERT INTO settlement_batch_rows (batch_id, row_number, raw_line, status, error_message)
SELECT batch_id, row_number, COALESCE(raw_line, ''), 'FAILED', error_message
FROM settlement_record_failures
WHERE id IN (SELECT MIN(id) FROM settlement_record_failures GROUP BY batch_id, row_number);

DROP TABLE settlement_record_failures;

-- Batches interrupted before this migration never had their rows saved, so
-- there is nothing to resume. Close them; the file can safely be re-uploaded.
UPDATE settlement_batches
SET status = 'COMPLETED_WITH_ERRORS', completed_at = now()
WHERE status IN ('RECEIVED', 'PROCESSING');
