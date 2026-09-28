-- ShedLock's own lock table (JDBC provider). One row per lock name; a
-- scheduler instance holds the lock by successfully updating lock_until
-- into the future, which fails (0 rows affected) for every other instance
-- trying the same lock at the same time.
CREATE TABLE shedlock (
    name       VARCHAR(64) NOT NULL,
    lock_until TIMESTAMP(3) NOT NULL,
    locked_at  TIMESTAMP(3) NOT NULL,
    locked_by  VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
);
