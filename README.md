# SentriLend

[![CI](https://github.com/harg-15/sentrilend/actions/workflows/ci.yml/badge.svg)](https://github.com/harg-15/sentrilend/actions/workflows/ci.yml)

SentriLend helps a lender see which loans are going bad. It scores every loan from how it is being repaid, alerts the loan officer when one slips, and processes bulk payment files without losing a payment or counting one twice.

**Live demo: [sentrilend.onrender.com](https://sentrilend.onrender.com)**. Choose a demo login; no sign-up needed. It runs on free hosting that sleeps when idle, so the first visit can take about a minute.

![The portfolio page: every loan as a tile sized by amount and coloured by risk](docs/screenshots/portfolio.png)

## What it does

- **Scores loans every night.** Four rules (paying on time, missed installments in a row, part-payments, principal repaid) combine into a health score from 0 to 100 and a risk level.
- **Raises alerts** when a loan drops to a worse level. Officers see and handle their own.
- **Processes payment files** of up to 10,000 rows in the background, with live progress. Bad rows are listed with the reason and the rest go through.
- **Survives crashes.** If the server dies halfway through a file, it finishes the remaining rows after a restart.
- **Has three roles:** loan officer, risk analyst and admin.

| Processing a payment file | One loan's payments |
|---|---|
| ![A finished payment file with two failed rows explained](docs/screenshots/payments.png) | ![A loan with missed installments shown in red](docs/screenshots/loan.png) |

| Sign in | On a phone |
|---|---|
| ![The sign-in page with two demo logins](docs/screenshots/sign-in.png) | <img src="docs/screenshots/phone.png" width="260" alt="The portfolio page on a phone"> |

## How it works

```mermaid
flowchart LR
    B[Browser] -->|JWT| A[Spring Boot API]
    A --> P[(PostgreSQL)]
    A --> R[(Redis: cache, rate limits)]
    A -->|save file, reply 202| Q[Saved rows]
    Q --> W[Background workers]
    W -->|payment + row status<br>in one transaction| P
    N[Nightly jobs] -->|scores, alerts, snapshot| P
```

**No payment is counted twice.** Each payment carries the bank's reference. The code locks the installment, checks whether that reference is already recorded, and a unique constraint in Postgres backs it up.

**No payment is lost in a crash.** Every row is saved before processing starts. A payment and its row's "done" mark are saved in the same transaction, so after a crash the unfinished rows are exactly the ones left to do.

**Nightly jobs run once** even with several copies of the app running, using a lock row in Postgres (ShedLock).

[ARCHITECTURE.md](ARCHITECTURE.md) explains each design choice, including things that were tried and removed.

## What was tested

| Question | Result |
|---|---|
| Kill the server during a 9,000-row upload? | After a restart, all 9,000 payments were recorded: none lost, none repeated |
| Stop Redis during an upload? | The upload finished and logins kept working |
| Upload the same file twice? | Every payment recognised, none recorded again |
| Same payment sent twice at the same moment? | Recorded once |
| Ten part-payments for one installment at once? | They add up, and it is marked paid |
| A payment arrives while the nightly job is marking overdue installments? | It stays paid |
| One loan can't be scored? | The nightly job still scores all the others |
| The payment gateway accepts a call and never answers? | Given up on after 2 seconds per try |
| Start the app while Redis is down? | It starts and works; rate limits return when Redis does |
| How much faster is processing rows in parallel? | About 7 times: 753 to 5,403 records per second (5,000 rows, 15 threads, local PostgreSQL) |

The benchmark is `SettlementIngestionThroughputBenchmark`. Numbers depend on the machine and database, so compare the ratio, not the raw speed.

106 automated tests run on every push. The ones about locking, crashes and permissions use a real PostgreSQL through Testcontainers, not an in-memory database.

## Tech

Java 21, Spring Boot 4, Spring Security (JWT), Spring Data JPA, PostgreSQL, Flyway, Redis, ShedLock, Resilience4j, JUnit 5, Mockito, Testcontainers, Docker, GitHub Actions. The web page is plain HTML, CSS and JavaScript served by the app, with no build step.

The payment gateway is simulated: there is no real one behind it. It exists to show a circuit breaker and retries around an outside service.

## Run it

You need Docker.

```bash
git clone https://github.com/harg-15/sentrilend.git
cd sentrilend
cp .env.example .env      # set DB_PASSWORD and JWT_SECRET (openssl rand -hex 32)
docker compose --profile app up --build
```

Open http://localhost:8080 and choose a demo login. The API docs are at `/swagger-ui.html`.

To run it from your IDE instead, start only the databases with `docker compose up -d`, then:

```bash
set -a && source .env && set +a && mvn spring-boot:run
```

### Settings

| Variable | What it does |
|---|---|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL connection |
| `JWT_SECRET` | Signs login tokens; at least 32 characters |
| `SPRING_DATA_REDIS_URL`, or `REDIS_HOST` and `REDIS_PORT` | Redis connection |
| `ADMIN_USERNAME`, `ADMIN_PASSWORD` | Creates the first admin. Only admins can add users |
| `DEMO_ENABLED` | `true` fills an empty database with made-up loans and demo logins. Never use it with real data |

### Tests

Docker must be running: some tests start their own PostgreSQL.

```bash
docker compose up -d redis
mvn verify
```

## Deploy

`render.yaml` sets up the app and Redis on Render's free plan, with PostgreSQL on Neon. In Render choose **New > Blueprint**, pick this repository, and enter the three `DB_` values from Neon.

## Author

Harshit Goyal ([@harg-15](https://github.com/harg-15))
