# SentriLend

A loan portfolio risk monitoring and bulk settlement ingestion backend, built as a fintech-grade engineering exercise on top of a real domain (loans, repayments, settlements) rather than a toy CRUD app. Every feature below exists because it fixes a specific, real gap — not as a checklist item — and every claim in the metrics table is measured against real infrastructure (Postgres, Redis, Testcontainers), not asserted.

For the full architecture write-up — why each tool was chosen, how the pieces fit together, worked examples — see [`ARCHITECTURE.md`](ARCHITECTURE.md).

## What it does

- Tracks a portfolio of loans and their installment schedules, computes a per-loan risk score via a strategy-pattern scoring engine, and raises alerts when a loan's risk tier degrades.
- Ingests settlement/repayment data two ways: a manual single-record API, and a bulk CSV upload path (virtual-thread fan-out, per-row failure tolerance, idempotent against duplicate/retried records).
- Runs nightly scoring and portfolio-snapshot jobs, safe across multiple app instances (distributed locking — no duplicate alerts from concurrent scheduler runs).
- Protects a simulated external payment-gateway call with a circuit breaker, retry, and bulkhead, so one slow/failing downstream call can't cascade or hang the app.
- JWT-based auth with role-gated endpoints (`LOAN_OFFICER`, `RISK_ANALYST`, `ADMIN`), a correlation-ID filter and audit-logging interceptor on every mutating request, and Prometheus-scrapeable metrics throughout (HTTP, JVM, cache, circuit breaker, retry, bulkhead).

## Tech stack

| Concern | Tool | Why |
|---|---|---|
| Language / runtime | Java 21 | Virtual threads for the bulk-ingestion path |
| Framework | Spring Boot 4.1.1 / Spring Framework 7.0.9 | Industry-standard, current major version |
| Database | PostgreSQL, schema-versioned via Flyway | No unversioned schema drift in a system holding financial data |
| Caching / locks / rate limiting | Redis via Redisson (`RLock`, `RRateLimiter`) + Spring Cache | Distributed lock fast-path, fleet-wide rate limiting, response caching |
| Scheduler safety | ShedLock | Cross-instance `@Scheduled` locking — no duplicate nightly-job side effects |
| Resilience | resilience4j (circuit breaker, retry, bulkhead) | Wired via the core config API, not the Spring Boot starter |
| Testing | JUnit 5, Mockito, Testcontainers (Postgres), WireMock, JaCoCo | Unit tests mock; concurrency/database-guarantee tests run against real infra |
| Observability | Micrometer + Prometheus, Actuator | Every custom subsystem's metrics (cache, locks, circuit breaker) feed the same `/actuator/prometheus` endpoint as the framework's own |
| API docs | springdoc-openapi (Swagger UI) | Auto-generated from the controllers, always in sync |

See `ARCHITECTURE.md` §7 for the full tool-by-tool rationale, including what was deliberately not built (Kafka) and why.

## Getting started

### Prerequisites

- Java 21+
- Maven 3.8+
- Docker (for the Compose stack below, or point at your own Postgres/Redis)

### Local infrastructure

```bash
docker compose up -d
```

Starts Postgres and Redis matching the defaults below. (Docker is also used by the Testcontainers-backed integration tests — see Testing.)

### Configure and run

1. Copy the environment template and fill in real values (`DB_PASSWORD` and `JWT_SECRET` have no defaults and the app will not start without them):
   ```bash
   cp .env.example .env
   ```
2. Run:
   ```bash
   set -a && source .env && set +a && mvn spring-boot:run
   ```

Flyway migrates the schema automatically on startup — no manual `CREATE DATABASE` beyond the database itself existing.

### API documentation

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI JSON: `http://localhost:8080/api-docs`

## Testing

```bash
mvn test
```

Runs the full unit-test suite (Mockito-mocked, H2 for anything needing a datasource) with no external services required. Docker-gated integration tests — the ones that prove a real database-level guarantee (a unique constraint, a distributed lock) rather than application logic — are correctly **skipped**, not failed, without Docker:

```bash
mvn test -Dtest=ScoringSchedulerLockTest,RepaymentIdempotencyPostgresRaceTest
```

A database-level guarantee (a unique constraint, a distributed lock) is only proven by testing against the real target database — H2 alone can give a false pass, since it doesn't serialize concurrent transactions against a unique index the same way Postgres does. That's why the Docker-gated tests above exist as a separate category, not folded into the default `mvn test` run.

## Engineering highlights — measured, not claimed

Every number below comes from an actual run against real infrastructure (Postgres, Redis, or Testcontainers).

| Area | Before | After | How it was proven |
|---|---|---|---|
| Scheduler safety | 2 concurrent scheduler instances → 2 duplicate `RiskAlert`s for the same tier-degrade | Exactly 1 alert | Testcontainers-Postgres, two real Spring contexts, `CountDownLatch`-forced simultaneous triggers |
| Repayment idempotency | No idempotency key — a retried settlement event double-counts a payment | Duplicate insert structurally rejected by a DB `UNIQUE` constraint, resolved to the original result | Testcontainers-Postgres concurrent-insert race (H2 alone gives a false pass here) |
| Bulk settlement ingestion | No bulk path — one record per HTTP request | 4,698 rec/sec (platform pool) / 4,256 rec/sec (virtual threads), both bounded by the same connection-pool-aware semaphore, vs. 258 rec/sec sequential | `SettlementIngestionThroughputBenchmark`, 5,000 rows against real Postgres |
| Rate limiting | Unbounded — a retry storm can overwhelm the app | Exact, fleet-wide cap (Redis token bucket) | 10 rapid requests against a 5/sec-limited endpoint returned precisely 5×`201` then 5×`429` |
| Response caching | Every portfolio read hits Postgres | Redis-cached, verified cache hit (no DB query) on the second read | Measured **and reported honestly even where the result was negative**: p50 latency was *not* improved for this dataset size (9ms cached vs. 7ms uncached) — the query was already too cheap for caching to pay for itself; DB load reduction is the real, still-valid benefit |
| Payment-gateway resilience | An unprotected call to a failing downstream can retry forever or block | Circuit breaker opens after a 50% failure-rate threshold and short-circuits further calls with zero network round-trips | WireMock fault injection: 4 consecutive failures open the circuit; the 5th call is proven never to reach the (simulated) gateway |
| Test coverage | 4 pre-existing tests, 0% coverage on core scoring/repayment logic | 85 tests (Mockito + Testcontainers + WireMock), Mockito unit-test safety net on every service touched | JaCoCo report, `mvn test` |

## Project structure

```
src/main/java/com/sentrilend/
├── controller/   REST endpoints, role-gated via @PreAuthorize
├── service/      business logic
├── repository/   Spring Data JPA
├── entity/       JPA entities
├── dto/          request/response DTOs
├── enums/        LoanStatus, LoanType, RiskTier, InstallmentStatus, AlertStatus, Role
├── exception/    domain exceptions + a global handler
├── scoring/      strategy-pattern risk scoring engine
├── scheduler/    nightly cron jobs, ShedLock-protected
├── security/     JWT auth
├── web/          correlation IDs, audit logging, rate limiting (filters/interceptors)
├── config/       infra @Configuration beans (ShedLock, Redis cache, ingestion executor, Resilience4j)
├── ingestion/    bulk settlement CSV upload
├── lock/         Redis-backed distributed lock
├── ratelimit/    Redis-backed rate limiter
└── resilience/   circuit breaker + retry + bulkhead around a simulated payment gateway
```

See `ARCHITECTURE.md` for the reasoning behind each package's design.

## License

MIT
