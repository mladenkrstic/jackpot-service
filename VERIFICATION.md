# Verification and requirement coverage

The unit tests use a controlled clock and draws without starting Spring or Docker. [PolicyTest](src/test/java/com/sporty/jackpot/PolicyTest.java) checks calculations, [JackpotServiceTest](src/test/java/com/sporty/jackpot/JackpotServiceTest.java) checks decisions and transaction ordering, and [BoundaryTest](src/test/java/com/sporty/jackpot/BoundaryTest.java) checks input, mapping and Kafka collaborators.

The integration column refers to [JackpotIT](src/test/java/com/sporty/jackpot/JackpotIT.java) unless stated otherwise. It exercises the running service over a random HTTP port with H2 and a Testcontainers Confluent broker. [BrokerFailureIT](src/test/java/com/sporty/jackpot/BrokerFailureIT.java) owns another broker so it can stop it. Neither test replaces the producer or consumer.

## Traceability

The names below are Java test methods. [Cases](src/test/java/com/sporty/jackpot/Cases.java) supplies the same inputs to both levels. The 17 arithmetic rows list their stake, amount, snapshot, draw and outcome independently of the strategies.

| Rules and observations | Unit methods | Integration methods |
| --- | --- | --- |
| BR-01, BR-02. Topic, jackpot key, four JSON fields, broker acknowledgement, separate consumption | `acceptedAfterAcknowledgement`, `eventContract`, `listenerDelegatesAndPropagatesFailures` | `publishesStableJson`, `consumesExample`, `contributionAndDraw` |
| BR-01, AC-07. Missing, null, blank, empty, numeric and long IDs, invalid path ID, missing, null, zero, negative, malformed, quoted, oversized and over-precision stakes, extra fields and malformed or trailing JSON | `invalidSubmission`, `discardsInvalidEvents`, `rejectsBadEvent` | `invalidSubmission`, `discardsInvalidEvents` |
| BR-01. Unconfirmed send, synchronous failure, rejected future and timeout | `brokerFailure`, `missingAcknowledgement` | `BrokerFailureIT.outageBeforePublication` |
| BR-02, BR-03, AC-07. Unknown jackpot, no new pool or reward, other pools untouched | `unknownJackpot`, `guardsPoolOwnership`, `bothContributionOrders` | `unknownJackpot`, `bothContributionOrders` |
| BR-02 to BR-04, BR-11, AC-01. Stake 20, contribution 1, balance 1001, loss at 42, replay without reward | `contributionAndDraw`, `checksUnderLockBeforeDrawing`, `pendingThenRedelivery` | `contributionAndDraw` (AC-01) |
| BR-03, BR-04, BR-11, AC-02. Preserve A's snapshot, pay 1006, replay, keep B eligible at 1000 | `livePrizeAndResetEligibility` | `livePrizeAndResetEligibility` |
| BR-03. No client-supplied evaluation body or draw | `refusesClientPayout` | `refusesClientPayout` |
| BR-05. Both independent policy families, four pairings, ignored inactive settings | `contributionAndDraw` | `contributionAndDraw` |
| BR-05 to BR-08. Invalid seed or balance, policy names, missing and invalid active parameters, floor ordering, decay, limits and bounds | `rejectsBadPolicy` (27 rows), `contributionAndDraw` | `rejectsBadPolicy` (27 rows), `contributionAndDraw` |
| BR-06 to BR-08, AC-03. 5% contribution and draws 51.48, 51.49, 51.50 at 51.49% | `contributionAndDraw` (AC-03) | `contributionAndDraw` (AC-03) |
| BR-07, BR-08, AC-04. Rate floor, exact limit and overshoot, no early draw, uncapped payout | `contributionAndDraw` (AC-04), `livePrizeAndResetEligibility` | `contributionAndDraw` (AC-04) |
| BR-06, BR-07, AC-09. Round a half cent up, preserve zero-cent eligibility and maximum stake | `contributionAndDraw` | `contributionAndDraw` |
| BR-07, BR-08. Initial rate and chance, 0% and 100% rates and chances, zero pool win, draws either side of one third | `contributionAndDraw` | `contributionAndDraw` |
| BR-03, BR-09, AC-05. Pending before consumption, equivalent decimal scales, delivery after commit, independent owner, pool and stake conflicts | `pendingThenRedelivery`, `fieldConflict` | `pendingThenRedelivery`, `fieldConflict` |
| BR-09, BR-10. Same ID racing on one or two jackpots | `uniqueKeyRace` | `uniqueKeyRace` |
| BR-04, BR-10, AC-06. Same bet, win and loss, one draw and identical results | `checksUnderLockBeforeDrawing` | `checksUnderLockBeforeDrawing` |
| BR-10, AC-08. Both orders of 1 and 5, serial snapshots and final balance 1006 | `bothContributionOrders` | `bothContributionOrders` |
| BR-08, BR-10, AC-10. Two bets at the limit, one 2000 reward and one loss | `limitCanPayOnlyOnce` | `limitCanPayOnlyOnce` |
| BR-10. Contribution racing a winning evaluation | `contributionAroundDraw` | `contributionAroundDraw` |
| BR-09 to BR-11. Rollback after earlier writes, subsequent success and safe Kafka retry | `rollsBackAndRetries`, `listenerDelegatesAndPropagatesFailures` | `contributionRollback`, `evaluationRollback`, `retriesDeliveryAfterRollback` |
| BR-11. Ownership, stake, timestamps, original snapshot and persisted wins and losses | `contributionAndDraw`, `livePrizeAndResetEligibility` | `contributionAndDraw`, `livePrizeAndResetEligibility` |

[FlowFixture](src/test/java/com/sporty/jackpot/FlowFixture.java) uses Awaitility for bounded reads of committed state. It keeps submission and evaluation outside polling. [KafkaProbe](src/test/java/com/sporty/jackpot/KafkaProbe.java) checks the committed position past each rejected or repeated delivery. Race tests start independent callers at a barrier. Temporary H2 constraints fail the final balance write to expose partial commits. Only the integration tests use real concurrent database transactions.

## Results

Verified on Windows with JDK 21, the Maven 3.9.11 wrapper, Docker Desktop running Linux containers and Python 3.12. The following totals come from the final Surefire and Failsafe XML reports.

| Command | Tests passed | Failures | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| `.\mvnw.cmd clean test` | 141 unit | 0 | 0 | 0 |
| `.\mvnw.cmd clean verify` | 141 unit + 126 integration | 0 | 0 | 0 |

The unit total comprises 70 boundary, 12 service and 59 policy cases. The integration total comprises 125 flow and storage cases and one real broker outage. The outage produced HTTP 503 as expected. The retry test committed one receipt after the database fault was removed.

JaCoCo reported **76/76 lines and 52/52 branches** across all ten executable domain classes. The two strategy interfaces have no executable code. The class-level checks passed with unit data alone. An isolated check with empty execution data rejected all ten classes. The generated report is at `target/site/jacoco/index.html`.

### Manual run

`docker compose config` passed. From an extracted source archive without local build output, `docker compose up --build` ran all 141 unit tests and built the executable JAR. Both services became healthy. The Swagger UI configuration pointed to `/jackpot.yaml`, whose bytes matched the checked-in contract. The README curl example returned 202 for `bet-1` and two identical HTTP 200 results paying 1,001.00.

The [manual script](scripts/manual_test.py) observed the following results against Compose.

| Input | Submission | Evaluation and replay |
| --- | --- | --- |
| 20.00 on `always-win` | 202 | Five pending 404 responses with `NO_CONTRIBUTION`, then 200 with `won=true` and `rewardAmount=1001.00`. Replay matched. |
| 100.00 on the same pool | 202 | 200 with `won=true` and `rewardAmount=1005.00` twice, confirming the reset. |
| 20.00 on `always-lose` | 202 | 200 with `won=false` twice, with no amount. |
| Zero stake | 400 `INVALID_REQUEST` | No evaluation requested. |

After `docker compose down`, `docker compose up -d --wait kafka` and `.\mvnw.cmd spring-boot:run` also passed the script using the host listener at `localhost:9092`. The local process and isolated Compose project were stopped, and its demo volume was removed. Pending response counts vary with consumer timing. The in-memory state and idempotency guarantees end with the application process.
