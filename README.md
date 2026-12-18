# Jackpot service

A Java 21 Spring Boot service accepts bets over HTTP, contributes through Kafka and settles rewards on request. H2 holds all business records in memory.

## Start and try it

From the repository root, with Docker running Linux containers, Docker Compose and free local ports 8080 and 9092, run

```sh
docker compose up --build
```

The first build downloads the JDK, Kafka and Maven dependencies, generates the API, runs the unit tests and packages the JAR. No host Java or Maven installation is needed. Check `docker compose ps` in another terminal. Once both services are healthy, open [Swagger UI](http://localhost:8080/swagger-ui/index.html) or the [OpenAPI contract](http://localhost:8080/jackpot.yaml). The base URL is `http://localhost:8080`.

| Seeded jackpot | Initial pool | Contribution | Win chance |
| --- | ---: | --- | --- |
| `always-win` | 1,000.00 | 5% | 100% |
| `always-lose` | 1,000.00 | 5% | 0% |
| `classic` | 1,000.00 | 5% | 1% |
| `progressive` | 1,000.00 | 10% down to 2% | 2% up to 100% at 2,000.00 |
| `rising-odds` | 1,000.00 | 5% | 0% up to 100% at 2,000.00 |
| `falling-rate` | 500.00 | 10% down to 2% | 1% |

For a repeatable end-to-end check, run [the manual script](scripts/manual_test.py) with Python 3.9+ in a second terminal. It uses only the standard library and generates fresh IDs. Use a clean demo stack with no other writers.

```sh
python3 scripts/manual_test.py
```

It checks Swagger, 20.00 and 100.00 stakes paying **1,001.00** and **1,005.00** respectively, a loss, exact decision replays and a rejected zero stake. It retries only `404 NO_CONTRIBUTION` for up to 20 seconds. Errors cause a nonzero exit. On Windows use `py -3 scripts/manual_test.py` if the Python launcher is installed.

### Send one bet by hand

In a shell with curl, submit the same example as in Swagger.

```sh
curl -i -H 'Content-Type: application/json' -d '{"betId":"bet-1","userId":"user-1","jackpotId":"always-win","betAmount":20.00}' http://localhost:8080/bets
```

Expect HTTP 202 and `{"betId":"bet-1"}`. Kafka has acknowledged the publication. The contribution may still be pending. Ask for the decision using only the path ID.

```sh
curl -i -X POST http://localhost:8080/bets/bet-1/evaluation
```

If the response is HTTP 404 with code `NO_CONTRIBUTION`, retry just the evaluation briefly. On a fresh pool the HTTP 200 body is `{"betId":"bet-1","won":true,"rewardAmount":1001.00}`. Running the second command again returns the same decision. A loss omits `rewardAmount`. Use a new bet ID for a different stake.

### Stop or reset

Run `docker compose down` to stop the stack. The Kafka volume survives. For a clean demo, run `docker compose down -v` in this project to delete its Kafka data and offsets, then start again.

**Lifetime matters.** H2 is empty on every application restart and recreates the [schema](src/main/resources/schema.sql) and [demo pools](src/main/resources/data.sql). Bet deduplication and stored decisions last only for that process. The Kafka group resumes from committed offsets, so previously processed bets are ordinarily absent after restart. Records without a committed offset can replay. A new group starts at the earliest retained record. Kafka contains no evaluation history. Use one application instance.

## How the service works

- **Submit.** The [OpenAPI YAML](src/main/resources/openapi/jackpot.yaml) generates the Spring interfaces and DTOs. MapStruct checks mappings to the immutable [event](src/test/resources/bet-submitted.json) and domain at compile time. `POST /bets` requires four fields. IDs are nonblank strings of up to 128 characters. Bet IDs use letters, digits, hyphens, underscores and non-leading dots so they fit a URL segment. A stake is a positive JSON number, up to 16 integer and two fractional digits. Even extra trailing fractional zeros are invalid. HTTP 400 `INVALID_REQUEST` prevents publication.
- **Listen to Yourself.** The service sends `betId`, `userId`, `jackpotId` and `betAmount` to `jackpot-bets`, keyed by `jackpotId`. Submission never reads H2. HTTP 503 `PUBLICATION_FAILED` means delivery was unconfirmed. Retry the same ID and payload. The service automatically creates three partitions and consumes with group `jackpot-contributions`. Only the consumer applies a contribution. It never draws.
- **Redelivery.** A globally unique bet ID binds its owner, jackpot and numeric stake. Equal stakes such as `20` and `20.00` match. Replays do nothing. Conflicts, unknown pools and invalid events are logged and skipped, so they cannot block a partition or change an earlier 202. A rejected event creates no new bet. Other processing failures retry with a one-second backoff. A persistent database failure can stall that partition. The offset is committed only after the transaction returns or a terminal event is handled.
- **Evaluate.** The caller must request `POST /bets/{betId}/evaluation` for each contributed bet. There is no automatic deadline. Missing contributions cause no draw and can remain missing for unknown jackpots. The first eligible request uses the stored owner and **live** pool, including intervening bets and resets. A win records the full pre-reset prize and restores the initial balance. A loss records a final decision, leaves the pool untouched and creates no prize. Other pending bets stay eligible. Replays never redraw.
- **Transactions.** Contribution and evaluation both lock the same jackpot row with `SELECT ... FOR UPDATE`. One transaction stores the bet, immutable receipt and updated balance. Another checks the decision under lock before drawing and commits the result, any reward and reset together. The bet supplies ownership and stake through foreign keys. A cross-pool bet ID race is resolved by the primary key and a fresh lookup after rollback. Failed transactions leave no partial writes.

### Policy choices

Each pool combines one contribution rule and one reward rule. Fixed rates and chances use the 0–100 scale. The two linear rules use the initial pool `S`, pre-contribution balance `P` and live evaluation balance `E`.

- The variable rate is `max(minRate, startRate − decay × (P − S))`. Both seeded variable rates decay by 0.01 percentage points per currency unit. In a single currency, use exact decimals and round `stake × rate / 100` once to cents, half up. Even zero cents earns a receipt and eligibility. Its snapshot is the post-addition balance.
- Below the limit the chance is `startChance + (100 − startChance) × (E − S) / (limit − S)`. At or above it the chance is 100% with no payout cap. The draw is uniform in `[0,100)`. Only strictly smaller draws win. Cross multiplication avoids division rounding.
- Startup checks only active settings. The seed must be nonnegative, the live balance at least the seed, fixed percentages in `[0,100]`, `0 ≤ minRate < startRate ≤ 100`, decay positive, `0 ≤ startChance < 100` and the limit above the seed.

Wallet transfers, ordinary settlement, sports results and administration are outside this service.

## Develop and verify

For local development, use JDK 21. Start the broker alone and run the app on the host.

```sh
docker compose up -d --wait kafka
./mvnw spring-boot:run
```

The default bootstrap address is `localhost:9092`. Compose sets `KAFKA_BOOTSTRAP_SERVERS=kafka:29092` inside the network. Stop the local process with Ctrl+C and run `docker compose down`. On Windows substitute `.\mvnw.cmd` for `./mvnw`. If an unzip tool dropped Unix permissions, use `chmod +x mvnw`. The Docker build applies this itself.

```sh
./mvnw clean test
./mvnw clean verify
```

The first command runs Surefire unit tests without Docker. The second also runs Failsafe integration tests on random HTTP ports with separate Testcontainers Kafka brokers and production H2 storage. Docker must be available. Compose can stay running. The build enforces 100% line and branch coverage per domain class using only Surefire execution data. Open `target/site/jacoco/index.html` after testing. XML results are under `target/surefire-reports` and `target/failsafe-reports`.

See the [test matrix and verification results](VERIFICATION.md).
