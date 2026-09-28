-- Idempotency key for repayments arriving from an external source (payment
-- gateway webhook, settlement file row). NULL for manually-entered
-- repayments via POST /api/repayments — that path is untouched by this
-- migration; only recordRepaymentIdempotent (added alongside this) sets it.
--
-- The UNIQUE constraint is the real guarantee: two rows can never exist for
-- the same (installment_id, external_reference_id) pair, even under
-- concurrent inserts — the database rejects the second one outright, rather
-- than relying on application code noticing a duplicate after the fact.
-- Multiple NULLs are allowed by standard SQL unique-constraint semantics
-- (NULL is never equal to NULL), so manual entries are unaffected.
ALTER TABLE repayments ADD COLUMN external_reference_id VARCHAR(255);
ALTER TABLE repayments ADD CONSTRAINT uq_repayment_installment_external_ref
    UNIQUE (installment_id, external_reference_id);
