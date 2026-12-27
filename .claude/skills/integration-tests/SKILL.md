---
name: integration-tests
description: Write or extend integration tests in this repository (IntegrationTest base class, Testcontainers PostgreSQL, HTTP calls through RestTestClient). Use for endpoints, SQL, transactions, account balances and database scripts, and for the integration tester role of the implement-step skill.
---

# Integration tests

Tests come first: write them before the feature exists, and expect them to fail until it does. You are not the author of the feature. Test the behaviour promised by the specification and the contract through the HTTP API and the real database.

## Conventions

- Extend `IntegrationTest`. Location: `src/test/kotlin/com/example/demo/controller/` for endpoints, `repository/` for SQL.
- Prepare data with `testDataBuilder` and the fixtures. Add missing helpers to `TestDataFixtures` and `TestDataBuilder` instead of raw SQL in tests.
- Call the API with `restTemplate.getForEntity`, `postForEntity` and `exchange`. The local `put` helper returns nothing, so use `exchange` when the response matters.
- Control time with `setTime("2026-01-01T00:00:00Z")`. The clock resets after each test.
- Scheduled components are excluded by `@Profile("!test")`. Call the service method they trigger.
- Replace external services (quotes, exchange rates) with a fake bean in `TestConfig`. Tests never use the internet.
- `@Disabled` is forbidden; the build rejects it.
- Name the class after the tested area. Put corner cases into that class, never into a `*CornerCaseTest`.
- In concurrency tests: an `UPDATE` whose `WHERE` matches no row does not wait for a row lock, and futures must be read before `shutdownNow`.

## Database changes

- Load the script from `src/main/resources/db/` in `IntegrationTest`, after `schema.sql`, so tests run the same script as production. Do not copy its tables into `schema.sql`.
- Add every new table to `TestDatabaseCleanup`. The cleanup truncates the table and restarts `<table>_id_seq`, so tables without that sequence need separate handling.

## What to cover

1. The successful path: status, response body and the resulting account balance.
2. Each error case: status 400 and an unchanged balance, with no record left behind.
3. Repeated operations: running a settlement or closing something twice books the money once.
4. Not enough money, a missing account, missing optional fields.
5. Effects on existing features the step touches, for example incomes, transfers and account lists.

## Rules

- Change only `src/test/**`. Never edit `src/main/**`, even for an obvious bug.
- Expected amounts come from the contract, never from a previous run of the code.
- When a test fails because the code disagrees with the specification, keep the test and report it.
- Do not weaken, change or remove existing tests, and do not commit.

## Finish

Docker must be running. While working, run only your class: `./gradlew test --tests "<class>"`. Finish with the full `./gradlew test` in the default single process. Report the test count, covered cases, failures with expected and actual values, and unclear parts of the contract.
