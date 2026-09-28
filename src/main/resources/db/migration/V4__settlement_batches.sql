-- Tracks one bulk settlement file upload end to end: how many rows it had,
-- how many were newly processed vs already-seen (idempotent hits) vs
-- outright failed, and when. One row per upload.
CREATE TABLE settlement_batches (
    id                BIGSERIAL PRIMARY KEY,
    source_file_name  VARCHAR(255) NOT NULL,
    status            VARCHAR(50)  NOT NULL DEFAULT 'RECEIVED',
    total_records     INTEGER      NOT NULL DEFAULT 0,
    processed_count   INTEGER      NOT NULL DEFAULT 0,
    duplicate_count   INTEGER      NOT NULL DEFAULT 0,
    failed_count      INTEGER      NOT NULL DEFAULT 0,
    created_by        VARCHAR(255),
    created_at        TIMESTAMP    NOT NULL DEFAULT now(),
    completed_at      TIMESTAMP
);

-- One row per CSV row that failed to process, so a batch with a handful of
-- bad rows can still complete instead of failing outright, and the bad
-- rows are inspectable afterward instead of silently disappearing.
CREATE TABLE settlement_record_failures (
    id             BIGSERIAL PRIMARY KEY,
    batch_id       BIGINT NOT NULL REFERENCES settlement_batches(id),
    row_number     INTEGER NOT NULL,
    raw_line       TEXT,
    error_message  VARCHAR(1000),
    created_at     TIMESTAMP NOT NULL DEFAULT now()
);

CREATE INDEX idx_settlement_record_failures_batch_id ON settlement_record_failures(batch_id);
