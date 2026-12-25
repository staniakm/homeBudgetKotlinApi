---
name: unit-tests
description: Write or extend fast unit tests (JUnit 5, Kotest matchers, Mockito, tag "unit") in this repository, without Spring or a database. Use for calculations, validation and branching in services, and for the unit tester role of the implement-step skill.
---

# Unit tests

Tests come first: write them before the feature exists, and expect them to fail until it does. You are not the author of the feature. Derive the expected results from the specification and the contract, not from what the code returns.

## Scope

- Calculations: interest, tax, rounding, dates, profit.
- Validation and decisions in services, with mocked repositories.
- Not here: SQL, transactions, JSON, HTTP. Those belong to the `integration-tests` skill.

## Conventions

- Location: `src/test/kotlin/com/example/demo/<layer>/`, the same package as the tested class.
- Annotate the class with `@Tag("unit")`. Do not extend `IntegrationTest`.
- Name tests as behaviour: `` `should reject deposit when end date is not after start date` ``.
- Mock with `org.mockito.Mockito`, assert with Kotest `shouldBe` and `shouldThrow`.
- Use `FakeClockProvider` for dates; never the real clock.
- Create `BigDecimal` from strings. `shouldBe` also compares scale, so expect the exact scale, for example `BigDecimal("10.00")`.
- `@Disabled` is forbidden; the build rejects it.

## What to cover

1. Every acceptance example from the contract, with a value calculated by hand. Show the calculation in a short comment when it is not obvious.
2. Boundaries: zero, one grosz, 0% and 100%, first and last day, leap year, end of month.
3. Every rejected input, checking that no repository write happened.
4. Every branch that changes an amount.

## Rules

- Change only `src/test/**`. Never edit `src/main/**`, even for an obvious bug.
- Do not copy the production formula into the test.
- When a test fails because the code disagrees with the specification, keep the test and report it.
- Do not change or remove existing tests, and do not commit.

## Finish

Run `./gradlew unitTest`. Report the test count, the covered rules, failures with expected and actual values, and anything in the contract that was unclear.
