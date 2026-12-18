# Jackpot service

This Java 21 Spring Boot service processes bets through Kafka and evaluates jackpot rewards on request.

## Run and test

| Goal | Command from the project root |
| --- | --- |
| Start the app and Kafka | `docker compose up --build` |
| Smoke-test the running application | `python3 scripts/manual_test.py` |
| Unit tests only | `./mvnw clean test` |
| Unit and integration tests | `./mvnw clean verify` |
| Stop, keeping Kafka data | `docker compose down` |
| Stop and delete Kafka data and offsets | `docker compose down -v` |

- **Demo.** Docker Compose, Linux containers and free ports 8080 and 9092. Docker supplies Java and Maven.
- **Smoke test.** Python 3.9+ (standard library only) and a clean, running demo.
- **Maven tests.** JDK 21 for both suites. Only integration tests need Docker. Testcontainers starts Kafka independently of Compose.
- **Windows.** Use `.\mvnw.cmd` for Maven and `py -3` if using the Python launcher.

In another terminal, run `docker compose ps`. When both services are healthy, open [Swagger UI](http://localhost:8080/swagger-ui/index.html) or run the [smoke test](scripts/manual_test.py). It prints `PASS` after checking Swagger, payouts of 1,001.00 and 1,005.00 across a reset, loss, replay and zero-stake rejection.

`verify` requires 100% line and branch coverage per domain class from unit tests alone. Under `target/`, see `site/jacoco/index.html`, `surefire-reports/` (unit) and `failsafe-reports/` (integration). [Test matrix and results](VERIFICATION.md)

## Try a bet by hand

Run the Swagger UI example for `POST /bets`, then `POST /bets/{betId}/evaluation` with `bet-1`. Alternatively, use curl.

```sh
curl -i -H 'Content-Type: application/json' -d '{"betId":"bet-1","userId":"user-1","jackpotId":"always-win","betAmount":20.00}' http://localhost:8080/bets
```

`202` with `{"betId":"bet-1"}` confirms Kafka publication. The contribution may still be pending.

```sh
curl -i -X POST http://localhost:8080/bets/bet-1/evaluation
```

`404 NO_CONTRIBUTION` means no draw occurred. Retry only the evaluation for up to 20 seconds. On a fresh pool, expect HTTP 200.

```json
{"betId":"bet-1","won":true,"rewardAmount":1001.00}
```

Repeat the evaluation for the same result. Try `always-lose` with a fresh ID for a loss without `rewardAmount`.

### Demo jackpots

| [Jackpot ID](src/main/resources/data.sql) | Initial pool | Contribution | Win chance |
| --- | ---: | --- | --- |
| `always-win` | 1,000.00 | 5% | 100% |
| `always-lose` | 1,000.00 | 5% | 0% |
| `classic` | 1,000.00 | 5% | 1% |
| `progressive` | 1,000.00 | 10% down to 2% | 2% up to 100% at 2,000.00 |
| `rising-odds` | 1,000.00 | 5% | 0% up to 100% at 2,000.00 |
| `falling-rate` | 500.00 | 10% down to 2% | 1% |

## Run locally or debug in an IDE

Stop the full stack first. For debugging, launch `JackpotApplication` in your IDE instead of the second command.

```sh
docker compose up -d --wait kafka
./mvnw spring-boot:run
```

Kafka uses `localhost:9092` on the host and `kafka:29092` inside Compose. Stop the host app before `docker compose down`.

## Processing and business rules

All four [request fields](src/main/resources/openapi/jackpot.yaml) are required. IDs must be nonblank (128 characters maximum). Bet IDs allow ASCII letters, digits, hyphens, underscores and non-leading dots. Stakes must be positive JSON numbers with up to 16 integer and two fractional digits, including trailing zeros. Invalid input returns `400 INVALID_REQUEST` before publication.

### Listen to Yourself

MapStruct converts the request DTO generated from [OpenAPI](http://localhost:8080/jackpot.yaml) to [BetSubmittedEvent](src/main/java/com/sporty/jackpot/kafka/BetSubmittedEvent.java) ([example JSON payload](src/test/resources/bet-submitted.json)). Submission publishes to `jackpot-bets` keyed by `jackpotId` without accessing H2. On `503 PUBLICATION_FAILED`, retry the identical payload because delivery is uncertain.

The service creates three partitions. Its `jackpot-contributions` group consumes the events and applies contributions without drawing winners.

- The first committed contribution binds each global bet ID to its owner, jackpot and stake. Replays do nothing (`20` equals `20.00`).
- Conflicts, unknown jackpots and invalid events are logged and skipped without reserving new IDs.
- Offsets advance after commit or terminal rejection. Other failures retry with a one-second backoff and can stall the partition.

### Evaluation and concurrency

Request one decision per contributing bet, with no deadline. Evaluation uses the stored owner and **live balance**, including intervening contributions and resets.

- A win pays the entire pool and restores its initial value. Pending bets remain eligible.
- A loss leaves the balance unchanged and creates no reward.
- Repeated requests return the stored win or loss without redrawing.

Both operations lock the jackpot row with `SELECT ... FOR UPDATE`. Each contribution commits the bet, immutable post-contribution snapshot and balance together. Evaluation rechecks the decision under lock and commits it with any reward and reset. Failures roll back all writes. Cross-pool ID races use the bet primary key and a fresh lookup after rollback.

### Calculations

Each jackpot independently sets fixed or variable rates and chances. `S` is the initial pool, `P` the balance before contribution and `E` the balance at evaluation.

- **Contribution.** Variable rate = `max(minRate, startRate − decay × (P − S))`. Demo decay is 0.01 percentage points per currency unit. In one currency, round the exact decimal `stake × rate / 100` once to cents, half up. Zero-cent contributions remain eligible.
- **Reward.** Below the limit, variable chance `p = startChance + (100 − startChance) × (E − S) / (limit − S)`. At or above it, `p = 100` with no payout cap. A uniform draw `u` in `[0, 100)` wins exactly when `u < p`. Cross multiplication avoids division rounding.
- **Startup.** Validate active settings only. Require `0 ≤ S ≤ balance`, fixed percentages in `[0, 100]`, `0 ≤ minRate < startRate ≤ 100`, positive decay, `0 ≤ startChance < 100` and `limit > S`.

### Restarts

Run one instance. Restarting recreates the [in-memory H2 database](src/main/resources/schema.sql) and demo pools, clearing bets, deduplication and decisions. Kafka keeps events and offsets across `docker compose down`. The group resumes at committed offsets, so uncommitted deliveries may replay. New groups start at the earliest retained event. Kafka stores no evaluation history.

Wallet transfers, ordinary bet settlement, sports results and administration are outside scope.
