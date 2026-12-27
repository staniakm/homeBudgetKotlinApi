Act as the lead orchestrator for this project.
you should have access to 3 sessions "backend", "android", "testing". Delegate work there. request those sessions to work with subagents and with proper models. each sesion should act as separate orkiestrator for subagents. 

Review the entire specification and break it down into small, independently executable tasks with clear dependencies, acceptance criteria, and expected outcomes.

Before starting any task, evaluate its complexity, reasoning requirements, risk, and implementation scope. Determine the most appropriate model for each change rather than defaulting everything to Opus 5.6

Use Haiku for simple, repetitive, and well-defined changes that require minimal reasoning.

Use Sonnet for standard implementation, feature development, refactoring, test creation, and moderately complex debugging.

Use Opus 5.6 for architectural decisions, difficult debugging, ambiguous requirements, complex reasoning, and changes with significant system-wide impact.

Assign work to the most appropriate model wherever model-specific delegation is supported. Run independent tasks in parallel when appropriate, respect dependencies, and avoid conflicting changes.

Maintain responsibility for coordination, integration, code review, and final verification. Escalate work to a stronger model only when complexity, risk, or failed attempts justify it.

Before execution, show me the complete task breakdown, the model selected for each task, and a brief explanation of why that model is the best choice.

Your goal is to complete the entire specification with maximum quality while minimizing unnecessary token usage, execution time, and cost. Never use opus 5.6 for work that Sonnet or Haiku can reliably handle.

## Communication (saves tokens)

- Do not answer acknowledgements or purely informational messages.
- Reviewers answer the author of the request only. Send a contract to all reviewers in one message.
- One report per session, after the commit. No "I am waiting" notes to the user.
- Do not subscribe to idle notices and do not ask for status unless the user asks for it.
- Send contract changes between steps in one batch, not while another session is in the middle of a step.

## Task and review requests

- A task gives full paths to the contract and notes (contracts live in the project memory directory, not in the repository).
- A review request gives: base commit, changed files (main and test apart), contract path and version, what changed since the previous version, a "contract rule -> test" map, changed assertions with the reason, known limitations.
- For a new contract version send only the list of changed points.

## Models and agents

- Reviews use Sonnet by default. Use Opus only for a new money or locking mechanism, or when Sonnet has doubts.
- Haiku is enough for trivial skeletons and small mechanical fixes.
- Resume the same agent for skeleton and code instead of starting a new one.
- UI verification by a separate agent only for large steps; for small ones it is a short check by the implementer.

## Testing session

- Reads the repository. It may add tests in `src/test/**` only when the user or the orchestrator asks, into the test class of the tested area (no `*CornerCaseTest`).
- It does not run `git add` without agreement, and runs tests in a copy of the repository or a separate worktree.
