-- Floating-point numbers can't hold most decimal fractions exactly, so rates
-- and incomes move to exact decimals like every other amount here.
ALTER TABLE loans ALTER COLUMN interest_rate TYPE NUMERIC(6,4) USING round(interest_rate::numeric, 4);
ALTER TABLE borrowers ALTER COLUMN annual_income TYPE NUMERIC(15,2) USING round(annual_income::numeric, 2);

-- How many times a settlement row was tried and hit a temporary database
-- error. Without a limit, one row that always hits it would keep its batch
-- unfinished for ever.
ALTER TABLE settlement_batch_rows ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0;

-- Postgres doesn't index foreign keys by itself.
CREATE INDEX idx_loans_borrower_id ON loans(borrower_id);
CREATE INDEX idx_risk_alerts_loan_id ON risk_alerts(loan_id);
