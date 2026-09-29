# SentriLend — Architecture

An explanation of SentriLend: what it is, why each design decision was made, and how the pieces fit together. Written so a reader with general backend experience but no prior exposure to this codebase can follow it end to end. `README.md` has setup and run instructions.

A Kafka-based ingestion pipeline was deliberately evaluated and left out, with the reasoning documented in §10 rather than hidden.

---

## Table of contents

1. What SentriLend is, in plain terms
2. The problem: why a basic CRUD app isn't enough
3. The domain model, explained field by field
4. The risk scoring engine, worked through with real numbers
5. How authentication and authorization actually work
6. Architecture: the settlement ingestion pipeline, step by step
7. Every tool: what it is, why the industry uses it, how it works, and its exact job here
8. Concurrency and correctness concepts you need to understand this design
9. Why observability tools exist, explained with a concrete example
10. Design decisions and trade-offs
11. Learning roadmap
12. Glossary

---

## 1. What SentriLend is, in plain terms

Imagine you work at a bank. The bank has given out thousands of loans — home loans, personal loans, vehicle loans. Every loan has a repayment schedule: the borrower is supposed to pay a fixed EMI (equated monthly installment) every month for the life of the loan.

Two things need to happen continuously:

1. **Someone needs to know, at all times, which loans are in trouble.** Not just "has this loan missed a payment" — that's too coarse. A borrower who has missed one payment out of thirty is a different risk than one who has missed three in a row. The bank needs a *score* that reflects the real behavioural pattern, and it needs that score recomputed automatically as new payments come in, so risk analysts can focus attention on the loans that need it, instead of manually reviewing thousands of loans every day.

2. **Payments need to be recorded, accurately, at scale.** When a borrower pays their EMI — usually via a bank auto-debit (NACH mandate) or a payment gateway — that payment needs to be matched to the right installment and recorded. In a real bank, these payments don't arrive one at a time through a web form. They arrive as **bulk settlement files**: at the end of each business day, the payment processor sends a file (or a stream of webhook events) listing every payment that cleared that day, for every borrower. A mid-sized lender might process tens of thousands of these in a single settlement batch. And because payment gateways use "at-least-once" delivery — meaning they retry a webhook if they don't get a fast enough acknowledgment — the same payment event can arrive more than once. If your system isn't built to handle that, you will double-count real money.

SentriLend does both jobs: a **risk scoring engine** for job 1, and a **settlement ingestion pipeline** for job 2. The rest of this document explains both in depth, plus the engineering choices that make job 2 fast, safe under concurrency, and observable.

---

## 2. The problem: why a basic CRUD app isn't enough

Here is what goes wrong if you build this system the naive way — as a simple REST API where each repayment is POSTed one at a time and nothing else changes.

**Problem A — it's too slow for the real workload.** If a settlement file has 50,000 rows and your API can only accept one repayment per HTTP request, ingesting one day's settlements means 50,000 sequential HTTP round trips. At even 20ms per request, that's over 16 minutes — for one day's batch, on one lender. This is why the ingestion pipeline needs to accept a whole file and process its rows **concurrently**, not one at a time.

**Problem B — duplicate events cause silent financial errors.** Say a borrower's ₹20,000 EMI payment clears. The gateway sends a webhook to SentriLend. SentriLend is slow to respond (maybe under load), so the gateway's retry logic — which exists specifically because networks are unreliable — sends the *same* webhook again three seconds later. If your repayment-recording code does not recognize "I have already processed this exact payment," it will record ₹20,000 twice, mark the installment as overpaid, and the borrower's account is now wrong. Nobody wrote a bug on purpose; the bug is the *absence* of a specific design choice: **idempotency**, meaning "processing the same event twice has the same effect as processing it once."

**Problem C — concurrent processing needs its own duplicate protection.** Even if you fix Problem B for two *sequential* retries, what about two *concurrent* ones — two threads (or two different app instances behind a load balancer) processing the same event at the exact same moment? Both threads can read "this payment doesn't exist yet" before either one has written it, and both proceed to insert it. This is a **race condition**, and it needs a different fix than problem B's fix (a database constraint alone isn't enough if you want to fail fast instead of relying on a caught exception under high contention — this is exactly why the design uses *two* layers: a fast distributed lock, and a database uniqueness constraint as the final guarantee).

**Problem D — scheduled jobs break silently under horizontal scaling.** SentriLend has two nightly jobs: one recomputes every loan's risk score, one takes a daily portfolio snapshot. In the original codebase, these are `@Scheduled` cron methods with no coordination between instances. Run one instance of the app, and it works fine. Run two instances (which you would do in production, for availability) and now *both* instances run the job at 1 AM, and you get duplicate risk alerts and possibly conflicting snapshot writes. This bug is real, latent, and undetectable in local development — it only shows up in production with more than one instance, which is exactly the kind of bug that is expensive to discover late and cheap to prevent early.

**Problem E — external dependencies fail, and your system needs to survive that.** A realistic settlement pipeline needs to verify transactions against a payment gateway API — an external call over an unreliable network. If a gateway call hangs and there's no timeout or circuit breaker, that hanging call holds a thread hostage. Enough hanging calls, and every thread in the pool is stuck waiting on a dependency that isn't coming back — the entire application goes down, even though the bug is in someone else's system. This is called **cascading failure**, and it is one of the most common real causes of production outages.

**Problem F — you can't fix what you can't see.** Without metrics, you don't know your ingestion throughput, your queue depth, or your p99 latency. You just have a vague sense that "it feels fine" until it doesn't, and then you have no data to diagnose why.

Every tool and pattern introduced later in this document exists to solve exactly one of these six problems, using SentriLend's real domain — not an abstract example.

---

## 3. The domain model, explained field by field

### Borrower

A person who has taken one or more loans. Fields: `fullName`, `email` (unique), `phone` (unique), `panNumber` (unique — a PAN is India's tax ID, used here as the unique identity anchor for a borrower), `address`, `dateOfBirth`, `annualIncome`, `employmentType`. A borrower has a list of `Loan`s.

### Loan

One loan taken by one borrower. Key fields:
- `loanType`: `HOME_LOAN`, `PERSONAL_LOAN`, or `VEHICLE_LOAN`.
- `principal`: the amount borrowed.
- `interestRate`: annual percentage rate.
- `tenureMonths`: how many months the loan runs for.
- `disbursementDate`: when the money was given to the borrower — the schedule's first due date is one month after this.
- `status`: `ACTIVE`, `CLOSED` (fully paid off), or `DEFAULTED`.
- `riskTier`: `STANDARD` → `WATCH` → `STRESS` → `NPA`, in increasing order of risk. ("NPA" — Non-Performing Asset — is real banking terminology for a loan that has effectively stopped being repaid.)
- `healthScore`: an integer 0–100, computed by the scoring engine (explained in section 4).
- `assignedOfficer`: which loan officer is responsible for this loan.

When a loan is created, SentriLend **automatically generates its entire repayment schedule** using the standard EMI formula:

```
EMI = P × r × (1+r)^n / ((1+r)^n − 1)
```

where `P` is principal, `r` is the *monthly* interest rate (annual rate ÷ 12 ÷ 100), and `n` is the number of months. Each month's installment splits into an interest component (shrinking over time, computed against the outstanding principal) and a principal component (growing over time) — this is the exact same math a real bank's loan management system runs. The very last installment absorbs whatever rounding remainder is left, so the loan pays off to exactly zero outstanding principal.

### LoanInstallment

One EMI in the schedule: `installmentNumber`, `dueDate`, `principalComponent`, `interestComponent`, `totalAmount`, and `status` (`PENDING` → `PAID`, or `OVERDUE`/`PARTIALLY_PAID` if things go wrong). An installment has a list of `Repayment`s (usually zero or one, but can be more if a borrower pays in parts).

### Repayment

One actual payment against one installment: `amountPaid`, `paymentDate`, `daysLate` (computed as the gap between `paymentDate` and the installment's `dueDate`, zero if paid on time or early), and `isPartial` (true if the payment doesn't cover the full installment amount).

### RiskAlert

Raised automatically, never manually, whenever a loan's `riskTier` gets *worse* (a "degrade" — e.g. `STANDARD` → `WATCH`). Records the `previousTier`, `newTier`, and is assigned to the loan's officer for follow-up. Alerts have a workflow status: `OPEN` → `ACKNOWLEDGED` → `RESOLVED`.

### PortfolioSnapshot

A single row per day, aggregating the entire active loan book: total active loans, NPA count and rate, average health score, total exposure (sum of outstanding principal), exposure broken down by loan type, and a count of loans in each risk tier. This is what powers portfolio-level dashboards without recomputing aggregates from scratch on every read.

### User

A bank employee, not a borrower. Has a `role`: `LOAN_OFFICER` (manages individual loans), `RISK_ANALYST` (reviews portfolio-wide risk), or `ADMIN`. Implements Spring Security's `UserDetails` directly — see section 5.

---

## 4. The risk scoring engine, worked through with real numbers

This is the most important piece of *business logic* in the codebase, so it's worth understanding exactly how it works, not just that it exists.

The engine (`ScoringEngine`) doesn't contain any scoring logic itself. It delegates to a list of `ScoringStrategy` implementations — this is the **Strategy design pattern**: each strategy is an independent, swappable unit that scores one specific behaviour, and the engine just combines their outputs. Spring automatically collects every `@Component` that implements `ScoringStrategy` into that list — you can add a fifth strategy by writing one new class, touching nothing else.

There are four strategies today, each producing a 0–100 score and carrying its own weight:

| Strategy | Weight | What it measures |
|---|---|---|
| `PaymentTimelinessStrategy` | 35 (highest) | Of installments due so far, what fraction were paid **and** paid with zero days late. This carries the most weight because timeliness is the strongest predictor of future default. |
| `OverdueStreakStrategy` | 30 | How many *consecutive* overdue/partial installments, counting backward from the most recent. Streak 0 → 100 points, 1 → 70, 2 → 40, 3 → 15, 4+ → 0. A streak matters more than isolated misses — one late payment eight months ago is very different from missing the last three in a row. |
| `PartialPaymentStrategy` | 20 | Of installments due, what fraction were paid in *full* (not partial). |
| `OutstandingPrincipalStrategy` | 15 (lowest) | The ratio of principal actually collected so far versus principal that should have been collected by now. |

**The combination formula:**

```
weightedScore = Σ(strategy.score × strategy.weight) / Σ(strategy.weight)
healthScore = round(clamp(weightedScore, 0, 100))
```

**A worked example.** Say a loan is 6 months into a 24-month tenure, has never missed a payment, but the most recent installment is currently overdue (borrower hasn't paid yet this month):

- `PaymentTimelinessStrategy`: 5 of 6 due installments were paid on time → 5/6 × 100 ≈ **83**
- `OverdueStreakStrategy`: 1 consecutive overdue installment → **70**
- `PartialPaymentStrategy`: 5 of 6 due installments paid in full → 5/6 × 100 ≈ **83**
- `OutstandingPrincipalStrategy`: roughly on schedule → close to **100**

```
weighted = (83×35 + 70×30 + 83×20 + 100×15) / (35+30+20+15)
         = (2905 + 2100 + 1660 + 1500) / 100
         = 8165 / 100
         = 81.65 → healthScore = 82
```

That score of 82 classifies as `STANDARD` (≥80). If that same borrower misses a *second* consecutive installment, the streak strategy drops from 70 to 40, which alone pulls the weighted score down enough to cross into `WATCH` (60–79) — and because the tier got worse, a `RiskAlert` is automatically raised for the loan's officer. This is the exact mechanism that replaces a human having to notice the pattern manually.

**Classification cutoffs:** `STANDARD` ≥ 80, `WATCH` ≥ 60, `STRESS` ≥ 40, `NPA` below 40. A brand-new loan with no installments due yet scores 100 by definition (there's nothing to have missed).

---

## 5. How authentication and authorization actually work

SentriLend uses **stateless JWT authentication**. Understanding *why* this shape was chosen, not just that it exists, matters:

**Why stateless matters.** A traditional session-based login stores "user X is logged in" in server memory or a shared session store. That means every server instance needs access to that session data, which means you need sticky load-balancing or a shared session cache — extra infrastructure, extra failure modes. A JWT (JSON Web Token) instead **encodes the user's identity directly into a signed token that the client holds and sends with every request.** The server doesn't need to remember anything between requests — it just needs to verify the token's signature. This is what "stateless" means, and it's why JWT is the default choice anywhere you expect to run more than one server instance.

**The actual flow:**

1. `POST /api/auth/login` with a username and password. `AuthService` delegates to Spring Security's `AuthenticationManager`, which checks the password against the BCrypt hash stored on the `User` entity (never the raw password — BCrypt is a one-way hash designed specifically to be slow, which makes brute-forcing stolen hashes impractical).
2. On success, `JwtService` issues a signed token containing the username and an expiry, and hands it back as the `AuthResponse`.
3. Every subsequent request carries that token in the `Authorization: Bearer <token>` header.
4. `JwtAuthFilter` — a `OncePerRequestFilter`, meaning it runs exactly once per incoming request, before the request reaches any controller — extracts the token, verifies its signature and expiry via `JwtService`, loads the corresponding `User` via `UserDetailsServiceImpl`, and if everything checks out, populates Spring Security's `SecurityContextHolder` with an authenticated principal for the rest of the request's lifetime.
5. `SecurityConfig` wires this filter to run *before* Spring Security's own default authentication filter, and marks the session policy `STATELESS` — explicitly telling Spring "do not create or use an HTTP session," which is what makes the whole thing actually stateless in practice, not just in theory.
6. Every controller method is annotated with `@PreAuthorize("hasAnyRole('LOAN_OFFICER','ADMIN')")` (or similar) — method-level authorization checked *after* authentication, per endpoint, based on the authenticated user's role.

**What's missing today, and why it's being added.** The current system checks *role* (can this kind of user call this endpoint at all) but does not enforce *ownership* — e.g., a `LOAN_OFFICER` querying `?officerId=7` doesn't actually get checked against their own id; it's just a filter parameter. The audit-logging interceptor (section 8, "web layer plumbing") is a first step toward closing that gap: it records who did what, so at minimum every mutating action is traceable, which is a real regulatory expectation for a lending system.

---

## 6. Architecture: the settlement ingestion pipeline, step by step

```
Client (Postman / Swagger UI / curl)
       │  HTTPS, JWT bearer token
       ▼
CorrelationIdFilter → RateLimitFilter → JwtAuthFilter → Spring Security (@PreAuthorize) → Controllers
                                                                                               │
                                                                                               ▼
                                                                                           Services
                                                                                               │
                                              ┌────────────────┬───────────────┬──────────────┤
                                              ▼                ▼               ▼              ▼
                                       Spring Data JPA   ScoringEngine   Redis (cache/    Resilience4j
                                              │                          lock/rate-limit)  (payment gateway)
                                              ▼
                                         PostgreSQL

Two @Scheduled cron jobs, ShedLock-protected against duplicate cross-instance runs:
  01:00 — ScoringScheduler: mark overdue installments, recompute every active
          loan's health score, close fully-paid loans, raise alerts on tier degrade
  01:30 — PortfolioSnapshotScheduler: aggregate the day's portfolio snapshot
```

The settlement ingestion path — the part that turns this from a CRUD app with a scoring feature into a system that demonstrates real backend engineering — handles bulk repayment files:

```
                    Settlement CSV upload (bulk, from a payment gateway/NACH file)
                                          │
                                          ▼
                              ┌───────────────────────┐
                              │  Parse & validate rows │
                              └───────────┬───────────┘
                                          ▼
                     ┌────────────────────────────────────┐
                     │ One virtual thread per row, bounded  │
                     │ by a semaphore sized to the DB pool  │  ← solves Problem A (throughput,
                     └────────────────────┬─────────────────┘    without overwhelming Postgres)
                                          ▼
                     ┌────────────────────────────────────┐
                     │ Redis lock check on (installmentId,  │
                     │ externalReferenceId) — fast-path dedup│ ← solves Problem C (fast path)
                     └────────────────────┬─────────────────┘
                                          ▼
                     ┌────────────────────────────────────┐
                     │ recordRepaymentIdempotent(): DB       │
                     │ unique constraint on the same pair    │  ← solves Problem B & C (final,
                     │ is the last, unbypassable guarantee   │     unbypassable guarantee)
                     └────────────────────┬─────────────────┘
                             success ◄─────┴─────► failure
                               │                      │
                               ▼                      ▼
                    installment/loan updated   recorded as a SettlementRecordFailure,
                                                batch continues for every other row
```

**Why each step exists, specifically:**

- **Virtual threads, one per row, bounded by a semaphore** solve the throughput problem without the failure mode a naive unbounded fan-out has: virtual threads remove the OS-thread cost of concurrency, but a downstream *pooled* resource (the database connection pool) is still a fixed size, so an explicit semaphore caps how many rows are doing database work at once, independent of how many virtual threads exist.
- **The Redis lock check** exists purely for speed: catching a duplicate before it ever reaches Postgres is cheaper than catching it via a failed database write and an exception-handling path, especially under concurrent load where many duplicate attempts might pile up on the database layer at once.
- **The database unique constraint** is the guarantee that actually cannot be bypassed. Redis is fast but not infallible — a lock can be lost to a crash or network partition — so the database constraint is the backstop that makes duplicate insertion structurally impossible, not just unlikely. Two layers, not redundancy for its own sake: one optimizes for speed, the other guarantees correctness.
- **Per-row failure isolation** means one bad row in a large file (bad data, an unknown installment) doesn't fail the whole batch — it's recorded and processing continues, which is what "partial failure tolerance" means in practice.

---

## 7. Every tool: what it is, why the industry uses it, how it works, and its exact job here

### Java 21 and virtual threads

**What it is.** Java 21 is a long-term-support release. Its headline feature for backend systems is *virtual threads*: lightweight threads managed by the JVM instead of the operating system.

**Why it matters, mechanically.** A traditional ("platform") thread is backed 1:1 by an OS thread, which is expensive to create (megabytes of stack, kernel scheduling overhead) — which is why applications use bounded thread *pools* rather than creating a thread per task. But when a platform thread blocks on I/O (waiting for a database, a network call, a file), it sits idle, still consuming that OS thread, doing nothing. If you have 10,000 concurrent I/O-bound tasks and a pool of 200 threads, 9,800 tasks simply queue and wait, even though the CPU itself is barely being used — the bottleneck is thread *count*, not compute.

A virtual thread is cheap enough (kilobytes, not megabytes) that you can create *millions* of them. When a virtual thread blocks on I/O, the JVM automatically unmounts it from its underlying OS "carrier" thread and mounts a *different* virtual thread onto that same carrier — so one OS thread can serve thousands of blocked virtual threads over time, without the application code looking any different from ordinary blocking code. This is why virtual threads matter specifically for I/O-bound work like the settlement pipeline: each row's processing involves a database write, which blocks — and blocking is exactly the scenario virtual threads are built for.

**Role in SentriLend.** Powers the ingestion pipeline's per-record processing, benchmarked directly against a fixed platform-thread pool on the same workload so the improvement is a measured number, not a claim.

### Spring Boot 4 / Spring Framework 7

**What it is.** The application framework everything is built on: dependency injection, auto-configuration, web serving, and a consistent way to wire in every other tool on this list (Actuator, Data JPA, Security, Redis). Version 4 runs on the newer Spring Framework 7.

**Why the industry uses it.** It removes enormous amounts of repetitive plumbing code, and the vast majority of production Java backend roles are Spring Boot roles — meaning the patterns learned here transfer directly.

**Role here.** The entire application.

### Spring Security + JWT

Covered in depth in section 5. Industry reason in one line: rolling your own authentication is how real breaches happen; a mature, heavily-audited framework handles the parts (password hashing, timing-attack resistance, session fixation) that are easy to get subtly wrong.

### Spring Data JPA + Hibernate

**What it is.** Maps Java objects to relational database rows and generates SQL queries from repository method names and annotations (`findByStatus`, `@Query`).

**Why the industry uses it.** Removes most hand-written JDBC boilerplate. The real skill isn't using it — it's knowing its failure modes: N+1 query problems (fetching a list, then lazily triggering one query per item), lazy-loading exceptions outside a transaction, and knowing when a native/derived query is the right tool instead of an ORM abstraction (e.g. the portfolio aggregation queries).

**Role here.** All entity persistence.

### PostgreSQL

**What it is.** An open-source relational database with strong transactional guarantees (ACID: Atomicity, Consistency, Isolation, Durability).

**Why the industry uses it.** Financial data is exactly the case where "eventually consistent" or "usually correct" isn't good enough — a repayment either happened or it didn't, and the database needs to enforce that with the same certainty every time, even under concurrent access.

**Role here.** Permanent source of truth for every entity. Also where the idempotency guarantee actually lives: a `UNIQUE` constraint on the repayment fingerprint means the database itself refuses a duplicate insert, regardless of what bug might exist upstream in the application code.

### Flyway

**What it is.** A database migration tool: every schema change is a numbered SQL file (`V1__...sql`, `V2__...sql`), checked into version control, applied in order, and tracked in a history table so Flyway always knows exactly what state a given database is in.

**Why the industry uses it.** Without it, there's no reliable way to know whether a developer's laptop, the test environment, and production all have the same schema. The alternative — Hibernate's `ddl-auto=update`, which SentriLend used before this rebuild — silently and automatically modifies the schema at application startup based on whatever the entity classes currently look like. That's convenient in early prototyping and genuinely dangerous afterward: it can't handle renames correctly (it just adds a new column and leaves the old one), it applies changes with no review step, and two developers can end up with silently different schemas with no record of why.

**Role here.** Owns the schema from this rebuild onward. Hibernate is set to `validate` mode — it checks that the entity mappings match the schema Flyway created, but it never modifies anything itself.

### Redis

**What it is.** An in-memory key-value store. Extremely fast (sub-millisecond) because it lives in RAM, and — unlike Postgres — is treated as *losable*: if Redis restarts and loses its data, the application should degr4de, not corrupt.

**Why the industry uses it.** Three distinct, common uses: (1) caching data that's expensive to compute or query but doesn't need to be perfectly fresh, (2) rate limiting — counting requests within a time window fast enough to check on every single request, and (3) distributed locking — coordinating "only one of my many server instances should do this right now" across a fleet of machines that don't share memory.

**Role here.** All three: caches the portfolio snapshot (read constantly, only written once a day, so caching it removes nearly all database load for that endpoint); rate-limits the settlement upload endpoint against a misbehaving or malicious retry storm; provides the fast-path duplicate-repayment lock described in section 7.

### ShedLock

**What it is.** A small library purpose-built for exactly one problem: making a `@Scheduled` job safe to run across multiple instances of the same application, using a shared lock (backed here by the database).

**Why the industry uses it.** Any team that runs more than one instance of an app with a cron job hits this problem eventually — usually by noticing duplicated side effects in production, which is a bad way to find out. ShedLock turns "hope only one instance's cron fires" into a guarantee.

**Role here.** Fixes a specific, real, already-identified gap: `ScoringScheduler` and `PortfolioSnapshotScheduler` have no cross-instance coordination today (Problem D, section 2).

### Resilience4j

**What it is.** A library providing related fault-tolerance patterns: **circuit breaker** (stop calling a dependency that's clearly failing, instead of hammering it and waiting on every call), **retry** (recover automatically from a transient failure, with backoff so retries don't stampede), and **bulkhead** (cap how many concurrent calls can be in flight to one dependency, so it can't consume every thread in the pool).

**Why the industry uses it.** This is the direct fix for Problem F in section 2 (cascading failure). Without it, one slow external dependency can take down an entire application that has nothing structurally wrong with its own code.

**Role here.** Wraps the payment-gateway verification call. Proven with WireMock tests that simulate a failing dependency and show the measured difference in behavior — success rate, and whether the circuit breaker actually opens — with versus without the wrapper.

### Spring Actuator + Micrometer, Prometheus, Grafana

**What they are.** Actuator exposes health and metrics endpoints out of the box. Micrometer is a vendor-neutral instrumentation API — you record a metric once, and it can be exported to any monitoring backend. Prometheus periodically scrapes those metrics and stores them as a time series. Grafana turns that time series into dashboards.

**Why the industry uses them.** You cannot operate what you cannot see. Without measured metrics, "the system is slow" is a feeling, not a fact — you don't know *which* part is slow, *how* slow, or whether a change actually helped. Section 9 goes into this in more depth, because it's a commonly misunderstood point.

**Role here.** Custom metrics for ingestion throughput, scoring job duration, cache hit ratio, circuit breaker state, retry attempts, and bulkhead saturation — the numbers that back every performance claim this project makes.

### Testing: JUnit 5, Mockito, Testcontainers, WireMock, Awaitility, k6

Each of these tools exists to answer a different question about correctness, and using all of them together (rather than just one) is itself a deliberate choice:

- **JUnit 5 + Mockito** answer: "does this one class's logic behave correctly, in isolation, given controlled inputs?" Mockito lets you replace a class's real dependencies (a repository, another service) with a fake ("mock") that you fully control, so the test is fast (no database, no network) and only exercises the logic you're actually testing.
- **Testcontainers** answers a different question: "does this code behave correctly against the *real* infrastructure it will run against in production?" A unit test that mocks the database can pass while the real SQL query it never actually ran is subtly broken. Testcontainers starts a real Postgres inside Docker, just for the duration of one test run, so integration tests exercise real behavior instead of a simplified stand-in.
- **WireMock** answers: "does my failure-handling code actually work when a dependency fails?" You cannot reliably ask a real external API to return a 500 error or hang for 30 seconds on demand — WireMock is a fake HTTP server you fully control, so you can simulate exactly the failure you want to test against.
- **Awaitility** answers a purely practical async-testing question: "how do I assert on something that becomes true eventually, without writing a flaky `Thread.sleep(2000)` and hoping 2 seconds was enough?" It polls a condition until it's true or a timeout is hit.
- **k6** answers: "what actually happens under load?" — turning "it feels fast" into a measured number (requests/sec, latency percentiles) and revealing the exact point where a system starts to degrade.

**Role here.** Unit tests for every service and scoring strategy (fast, no infrastructure). Integration tests — including the deterministic tests that reproduce the duplicate-repayment race condition and the un-locked-scheduler bug — run against real Testcontainers-backed Postgres. WireMock proves the resilience wrappers actually work.

### Web layer plumbing: filters and interceptors

**What they are, and how they differ.** A servlet **Filter** runs at the lowest level, wrapping the *entire* HTTP request/response cycle, before Spring's own dispatching logic even decides which controller to call. A Spring MVC **Interceptor** runs one layer up, around the controller method invocation specifically, and has access to which controller method was actually matched.

**Why this distinction matters here.** Something that must apply to *every single request*, including ones that get rejected before ever reaching a controller (like an unauthenticated request or a rate-limited one), belongs in a Filter — which is why the existing JWT check, and the new correlation-ID and rate-limiting logic, are filters. Something that needs to know the outcome of a specific controller call — like an audit log that records what action actually happened and whether it succeeded — fits better as an interceptor, because it can hook `afterCompletion`, after the controller has run and the response status is known.

**Role here.** `JwtAuthFilter` authenticates every request. `CorrelationIdFilter` generates a unique ID for each request and attaches it to the logging context (MDC), so every log line produced while handling that request — across the virtual threads processing a settlement batch concurrently — can be tied back to the one request that caused it. `RateLimitFilter` rejects requests over the configured rate before they reach a controller. `AuditLoggingInterceptor` records who did what, on every mutating endpoint — a real compliance expectation for a system handling loan and repayment data.

---

## 8. Concurrency and correctness concepts you need to understand this design

**Thread pool sizing is a decision, not a default.** "Number of CPU cores × 2" is a rule of thumb for CPU-bound work, and it's actively wrong for I/O-bound work like the settlement pipeline, where threads spend most of their time *waiting*, not computing. The right size depends on how much of each task's time is spent blocked versus computing, and needs to be measured, not guessed — which is exactly why this project benchmarks real configurations instead of asserting a number.

**Idempotency** means: processing the same event more than once produces the same result as processing it exactly once. It is *not* the same as "duplicates never arrive" — duplicates *will* arrive, because at-least-once delivery is a deliberate, correct design choice by payment gateways (better to retry and risk a duplicate than to drop an event and risk it silently vanishing). Idempotency is how you make that safe on your end instead of trying to prevent something you don't control.

**A race condition** happens when the correctness of a result depends on the relative timing of two or more threads, in a way the code doesn't account for. The classic shape here: thread A reads "no repayment exists yet for this fingerprint," thread B reads the same thing a moment later (before A has written anything), and now both proceed to insert — because each one only ever checked, it never *locked*. The fix isn't "check more carefully"; it's changing the operation so the check-and-write happens atomically, backed by a database constraint that makes the second write fail outright rather than succeed silently.

**The Java Memory Model** governs what one thread is guaranteed to see of another thread's writes. Two threads can genuinely disagree about a value's current state unless there is a defined *happens-before* relationship between them (a lock, a volatile field, a proper synchronization point) — this is why `volatile` alone is not a substitute for a lock: it guarantees visibility of a single variable's value, not atomicity of a multi-step operation like "read, then conditionally write."

**Bounded resources.** An unbounded queue accepting work faster than it can be processed doesn't fail cleanly — it just grows, consuming more and more memory, until the process runs out and crashes in a way that's hard to diagnose after the fact. Every queue and thread pool in this design has an explicit bound, and a defined behavior for what happens when that bound is hit (reject, block, or shed load) — chosen deliberately, not left as whatever the default happens to be.

**Deterministic concurrency testing.** You cannot reliably reproduce a race condition by just "running it a lot and hoping it happens." This project uses `CountDownLatch` to force two threads to start at *exactly* the same moment in a test, making a race reproducible on demand — which is also what makes "write a failing test, then fix the bug, watch the same test pass" a real, provable story instead of an anecdote.

---

## 9. Why observability tools exist, explained with a concrete example

Here's the misunderstanding these tools fix. Suppose the settlement ingestion endpoint feels "fast" in manual testing — you upload a file, it comes back quickly. That single, anecdotal experience tells you almost nothing about how the system behaves under real load, for two separate reasons:

**Averages hide the worst experiences.** Say 99 out of 100 requests take 50ms, and 1 takes 8 seconds — maybe it hit a cold cache, or got stuck behind a lock. The *average* is about 130ms, which looks completely fine. But if your system handles a million requests a day, that "rare" 8-second outlier is happening to roughly ten thousand of them — a real, repeated, bad experience for a meaningful number of users, entirely invisible in the average. This is why the industry looks at **percentiles** (p95, p99: "95% / 99% of requests were faster than this") instead of averages — they surface exactly the tail-end pain that averages erase.

**Without metrics, you're debugging blind.** If a request is slow, is it the database? A circuit breaker stuck open? A cold Redis cache? Without instrumentation at each of those points, "something is slow" gives you no next step. With Actuator/Micrometer exposing a metric at each stage, and Prometheus storing the history, a slowdown shows up as "cache hit ratio dropped to 40%" or "circuit breaker opened at 14:02" — an actual, specific, actionable fact.

This is also why every performance claim this project makes is backed by a measured number from k6 and Grafana, not a description of the code's design. "I added virtual threads" is a design decision. "Throughput went from 42 records/sec to 1,450 records/sec, measured with k6 against the same 50,000-row file" is evidence.

---

## 10. Design decisions and trade-offs

**Idempotency is two layers, not one.** A pre-check read handles the common non-concurrent retry cheaply; a database `UNIQUE` constraint is the guarantee that actually holds under concurrency, since two concurrent calls can both pass a pre-check before either has committed. A Redis lock sits in front of both as a fast-path optimization — under contention, the losing caller finds out from Redis in under a millisecond instead of racing a doomed insert against Postgres — but the database constraint remains the correctness guarantee whether or not Redis is available. Correctness and speed are deliberately separated: one layer can fail without the other becoming wrong.

**Database-level guarantees are tested against the real database, not H2.** H2's in-memory engine does not serialize two concurrent transactions against the same not-yet-committed unique-index entry the way Postgres does — a test proving a `UNIQUE` constraint holds under concurrency can pass on H2 and still be meaningless, because H2 simply isn't strict enough to catch the bug the test is supposed to catch. Any test whose entire point is a database-level guarantee (a constraint, a lock, an isolation-level behavior) runs against Testcontainers-Postgres instead.

**Virtual threads need an explicit concurrency bound on the resource they actually contend for.** Virtual threads remove the OS-thread cost of concurrency, but they do nothing about a downstream *pooled* resource — the database connection pool is still a fixed size. An unbounded virtual-thread-per-task fan-out over a large batch will spawn far more concurrent database calls than the pool can serve, and most of them simply queue for a connection instead of making progress. A `Semaphore` sized independently of the executor is what actually bounds concurrent database work; the executor choice and the concurrency bound are two separate decisions.

**Resilience4j is wired with its core config API directly, not a Spring Boot starter.** Composing the circuit breaker, retry and bulkhead programmatically (`Retry ∘ CircuitBreaker ∘ Bulkhead ∘ call`, resilience4j's documented order) avoids depending on a starter whose transitive dependencies aren't independently verified against this Spring Boot version, and keeps the composition visible in one place rather than spread across annotations.

**A benchmark's first number is a question, not an answer.** Measuring virtual threads against a fixed thread pool for the ingestion path took three corrections before the comparison was trustworthy: an unbounded semaphore-free run showed virtual threads losing badly (the real bug was connection-pool exhaustion, not the executor); a "fixed" version that bypassed the semaphore entirely showed the same wrong result for a different reason; and timing tasks from when they *start running* rather than from submission hid a bounded thread pool's queueing delay, making virtual threads look far worse than they were. The final, fair numbers — both executors bounded by the same semaphore, both timed from submission — showed comparable throughput, with virtual threads kept as the production choice because the real concurrency limit is the semaphore, tied to an actual resource, not a thread count baked into the executor.

**A Kafka-based ingestion pipeline was evaluated and deliberately not built.** It would add real durability guarantees — a settlement batch surviving a mid-processing crash — at the cost of real operational surface: partitioning, consumer groups, a dead-letter topic, broker fault-injection testing. That cost isn't justified once the actual correctness properties (idempotency, no duplicate processing, no lost updates) are already proven without a broker. It remains a natural next step if the project's scope changes, not a gap in what's here.

---

## 11. Learning roadmap

Read in this order; each step gives you the context the next one assumes.

1. **Core Spring Boot**: dependency injection, REST controllers, Spring Data JPA, Bean Validation.
2. **The domain**: `entity/`, then `scoring/ScoringEngine.java` and its four strategies (section 4 above walks through the math).
3. **JWT auth & Spring Security**: `JwtAuthFilter`, `SecurityConfig` (section 5 above).
4. **SQL migrations with Flyway**: why versioned schema changes replace `ddl-auto=update`.
5. **Concurrency fundamentals**: threads vs. virtual threads, bounded thread pools, the Java Memory Model basics (section 8).
6. **Idempotency and distributed locking**: why the same event arriving twice must never be double-processed, and the two independent layers that guarantee it here.
7. **Resilience patterns**: circuit breaker, retry with backoff, bulkhead — and the cascading-failure scenario they prevent.
8. **Observability basics**: what a metric is for, and why percentiles matter more than averages (section 9).

## 12. Glossary

- **Idempotent**: doing something twice has the same effect as doing it once.
- **Race condition**: a bug caused by the relative timing of concurrent operations, not by any single operation being wrong on its own.
- **At-least-once delivery**: a messaging guarantee that a message will be delivered one or more times, never zero — meaning consumers must expect and safely handle duplicates.
- **Circuit breaker**: a mechanism that stops calling a failing dependency for a cooldown period, instead of continuing to call it and wait on every failure.
- **Dead-letter topic/queue**: where a message goes after it has failed processing more times than a configured retry limit allows, so it's preserved and inspectable instead of silently lost.
- **p95 / p99 latency**: the response time under which 95% / 99% of requests complete — a way of measuring the worst common experience, not just the typical one.
- **Virtual thread**: a JVM-managed, cheap-to-create thread that can be unmounted from its OS thread while blocked on I/O, letting a small number of OS threads serve a very large number of concurrently-blocked logical threads.
- **Strategy pattern**: a design pattern where an algorithm is broken into interchangeable, independently swappable implementations of a common interface, selected or combined by a separate coordinating class.
- **Tenant isolation**: ensuring one user/organization's data is never visible to another's — noted in this document as a gap the current system does not yet fully enforce.

---

This document describes the design and the reasoning behind it. See `README.md` for setup, and the engineering-highlights table there for the measured numbers backing the claims above.
