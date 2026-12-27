---
name: implement-step
description: Deliver one step of a feature specification (for example docs/investments-spec.md) test-first, with separate subagents for the tests and for the feature code, ending in a verified commit. Use when asked to start, continue or finish a step or element of a specification in this repository.
---

# Deliver one specification step

The main session coordinates. It writes neither the feature nor its tests.
One run delivers one step. Never merge steps, and never start the next element before the user accepts the current one.

## Roles

| Role | May change | Must not change |
|---|---|---|
| Implementer | `src/main/**` | `src/test/**` |
| Unit tester | unit tests in `src/test/**` | `src/main/**` |
| Integration tester | integration tests and shared test setup in `src/test/**` | `src/main/**` |

Each role is a different subagent. The author of the feature never writes or edits its tests.

## Procedure

1. **Prepare.** Read `AGENTS.md` and the step in the specification. Check `git status`, that the branch is the agreed one and that Docker is running. Run `./gradlew test`; if it is not green, stop and report it.
2. **Write the contract.** Before any code, write down: endpoints, request and response fields with types, error cases, database changes, class and function signatures that unit tests will call, exception types, the layer that validates, canonical formats (for example of a hash), what the client needs, existing tests that the change breaks, and acceptance examples with numbers calculated by hand from the specification. An agent that drafts the contract returns only a summary with the open decisions. If the specification leaves a choice that affects money or data, ask the user.
3. **Skeleton.** Start the implementer (Haiku is enough for a trivial skeleton) for signatures only: new types, fields and functions from the contract, with `TODO()` bodies. No logic. Existing behaviour stays intact and `./gradlew compileKotlin` passes.
4. **Tests first.** Start the unit tester (skill `unit-tests`) and the integration tester (skill `integration-tests`) with the contract and the specification only. This may run in parallel with the skeleton. They write different files and do not run Gradle while others work.
5. **Red.** The main session runs the full suite. The new tests must fail because the behaviour is missing, not because of a compilation or setup error. Tests of existing behaviour must still pass. Review every new test that already passes: it may check nothing, or cover behaviour that was there before. Test defects go back to the tester.
6. **Green.** Resume the same implementer to write the smallest code that makes the tests pass. It may read and run the tests but never edit them. When it believes a test contradicts the contract, it reports that instead of bending the code. Decide against the specification who is wrong, and send test defects to the tester. Never weaken an assertion or change an existing test just to get a green run.
7. **Verify.** The main session itself runs the full `./gradlew test` once (the implementer does not repeat it), sends the output to a log file and reads only the summary and failures. Then it reads the diff: only files of this step, roles respected, existing endpoints unchanged. For build or dependency changes add `--warning-mode all`.
8. **Commit.** Only when everything passes. Stage the files of this step by name, never `git add -A`, because the repository holds unrelated untracked files. One step is one commit. No push, no deployment.
9. **Report** in Polish, in 1-3 sentences: what works now, the red and green test results, and any problem or skipped check.

## Rules to give the implementer

- Follow `AGENTS.md`: thin controllers, logic in `service`, SQL in `SqlQueries.kt`, access through `RepositoryHelper`.
- Implement only this step. No code for later steps.
- Use `BigDecimal` for money and state the rounding. Take dates from `ClockProviderInterface`, never from `LocalDate.now()`.
- Keep a balance change and its record in one `@Transactional` service method. Make a repeated settlement harmless with a conditional update, not only with a prior read.
- Optional JSON fields are nullable with the default applied in the service; Kotlin default values are not applied during deserialization here.
- Invalid input throws `IllegalArgumentException`, which `ErrorHandler` maps to 400.
- Database changes only add objects, in a script under `src/main/resources/db/` that the user runs by hand. Never connect to the production database.
- Do not touch `src/test/**`, do not commit, do not delete files.

## Environment

- Integration tests need Docker. If it is not running, say so; do not skip them.
- Run the suite in the default single process. Parallel test processes failed to connect to Docker on this machine.
- If subagents are unavailable, tell the user before doing both roles in one session.
