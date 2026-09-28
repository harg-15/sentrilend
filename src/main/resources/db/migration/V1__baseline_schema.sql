-- Baseline schema, matching the JPA entity mappings as of the Flyway cutover.
-- Hibernate is set to ddl-auto=validate: this file is now the single source
-- of truth for the schema, and Hibernate only checks entities against it.

CREATE TABLE users (
    id              BIGSERIAL PRIMARY KEY,
    username        VARCHAR(255) NOT NULL UNIQUE,
    email           VARCHAR(255) NOT NULL UNIQUE,
    password        VARCHAR(255) NOT NULL,
    role            VARCHAR(50)  NOT NULL,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE TABLE borrowers (
    id              BIGSERIAL PRIMARY KEY,
    full_name       VARCHAR(255) NOT NULL,
    email           VARCHAR(255) NOT NULL UNIQUE,
    phone           VARCHAR(50)  NOT NULL UNIQUE,
    pan_number      VARCHAR(20)  NOT NULL UNIQUE,
    address         VARCHAR(500) NOT NULL,
    date_of_birth   DATE         NOT NULL,
    annual_income   DOUBLE PRECISION NOT NULL,
    employment_type VARCHAR(100) NOT NULL,
    created_at      TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE TABLE loans (
    id                  BIGSERIAL PRIMARY KEY,
    borrower_id         BIGINT NOT NULL REFERENCES borrowers(id),
    loan_type           VARCHAR(50)  NOT NULL,
    principal           NUMERIC(15,2) NOT NULL,
    interest_rate       DOUBLE PRECISION NOT NULL,
    tenure_months       INTEGER NOT NULL,
    disbursement_date   DATE NOT NULL,
    status              VARCHAR(50) NOT NULL DEFAULT 'ACTIVE',
    risk_tier           VARCHAR(50) DEFAULT 'STANDARD',
    health_score        INTEGER DEFAULT 100,
    collateral_details  VARCHAR(500),
    assigned_officer_id BIGINT REFERENCES users(id),
    created_at          TIMESTAMP DEFAULT now(),
    updated_at          TIMESTAMP
);

CREATE TABLE loan_installments (
    id                   BIGSERIAL PRIMARY KEY,
    loan_id              BIGINT NOT NULL REFERENCES loans(id),
    installment_number   INTEGER NOT NULL,
    due_date             DATE NOT NULL,
    principal_component  NUMERIC(15,2) NOT NULL,
    interest_component   NUMERIC(15,2) NOT NULL,
    total_amount         NUMERIC(15,2) NOT NULL,
    status               VARCHAR(50) NOT NULL DEFAULT 'PENDING'
);

CREATE INDEX idx_installment_due_date ON loan_installments(due_date);
CREATE INDEX idx_installment_loan_id ON loan_installments(loan_id);

CREATE TABLE repayments (
    id              BIGSERIAL PRIMARY KEY,
    installment_id  BIGINT NOT NULL REFERENCES loan_installments(id),
    amount_paid     NUMERIC(15,2) NOT NULL,
    payment_date    DATE NOT NULL,
    days_late       INTEGER DEFAULT 0,
    is_partial      BOOLEAN DEFAULT FALSE,
    created_at      TIMESTAMP DEFAULT now()
);

CREATE TABLE portfolio_snapshots (
    id                        BIGSERIAL PRIMARY KEY,
    snapshot_date             DATE NOT NULL UNIQUE,
    total_active_loans        BIGINT,
    npa_loans                 BIGINT,
    npa_rate                  DOUBLE PRECISION,
    avg_health_score          DOUBLE PRECISION,
    total_exposure            NUMERIC(20,2),
    home_loans_exposure       NUMERIC(20,2),
    personal_loans_exposure   NUMERIC(20,2),
    vehicle_loans_exposure    NUMERIC(20,2),
    standard_count            BIGINT,
    watch_count               BIGINT,
    stress_count              BIGINT,
    npa_count                 BIGINT,
    created_at                TIMESTAMP DEFAULT now()
);

CREATE TABLE risk_alerts (
    id                   BIGSERIAL PRIMARY KEY,
    loan_id              BIGINT NOT NULL REFERENCES loans(id),
    previous_tier        VARCHAR(50),
    new_tier             VARCHAR(50) NOT NULL,
    alert_date           TIMESTAMP NOT NULL DEFAULT now(),
    status               VARCHAR(50) NOT NULL DEFAULT 'OPEN',
    assigned_officer_id  BIGINT REFERENCES users(id),
    notes                TEXT
);
