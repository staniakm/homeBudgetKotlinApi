---
name: implement-step
description: Deliver one step of a feature specification (for example docs/investments-spec.md) with separate subagents for the feature code and for the tests, ending in a verified commit. Use when asked to start, continue or finish a step or element of a specification in this repository.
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

1. **Prepare.** Read `AGENTS.md` and the step in the specification. Check `git status` and that the branch is the agreed one. Run `./gradlew test`; if it is not green, stop and report it.
2. **Write the contract.** Before any code, write down: endpoints, request and response fields with types, error cases, database changes, class and function signatures that unit tests will call, and acceptance examples with numbers calculated by hand from the specification. If the specification leaves a choice that affects money or data, ask the user.
3. **Implement.** Start the implementer with the contract and the rules below. It must finish with `./gradlew compileKotlin` passing.
4. **Test.** Start the unit tester (skill `unit-tests`) and the integration tester (skill `integration-tests`) with the contract and the specification. Do not pass them the implementer's report or reasoning. They may run in parallel only when they write different files, and they must not run Gradle at the same time.
5. **Resolve failures.** Decide against the specification who is wrong. Code defects go back to the implementer, test defects to the tester. Never weaken an assertion or change an existing test just to get a green run.
6. **Verify.** The main session itself runs the full `./gradlew test` and reads the diff: only files of this step, roles respected, existing endpoints unchanged. For build or dependency changes add `--warning-mode all`.
7. **Commit.** Only when everything passes. Stage the files of this step by name, never `git add -A`, because the repository holds unrelated untracked files. One step is one commit. No push, no deployment.
8. **Report** in Polish, in 1-3 sentences: what works now, the test result, and any problem or skipped check.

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
