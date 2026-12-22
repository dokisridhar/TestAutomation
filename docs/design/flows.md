# Flows: design note (draft)

Status: draft for review. No code written yet.

## Goal
Build one end-to-end test from pieces (step ranges) of several recordings, and run and deploy it like a single recording.

## Non-goals (first version)
- Editing the built flow by hand (edit the source recording or `flow.json`, then rebuild).
- Flow-level loops and CSV data (later slices).
- Replacing "starts after" (it stays for setup chains).
- Background agent, data loader, step probe (parked in AGENTS.md).

## Scenarios (to confirm with real recordings)
1. Create PO (recording A, steps 1-30) -> Approve PO (B, steps 5-20) -> Receive (C). The PO number is captured in A and used in B.
2. Same flow, run for several PO data sets.
3. A segment that repeats a block of lines inside one session.

## Data model
- `flows/<name>/flow.json`: ordered segments `{recording, from, to}`. References only, no copied steps.
- Build output: a normal `recordings/<name>/` plus the generated feature and page classes. Derived, never hand-edited, marked stale when a source changes.
- A flow is an item inside the project. It is not a project.

## Merge rules
- Keep only the first LOGIN and the first OPEN_FORMS.
- Check that the last window of one segment matches the first window of the next. Warn, do not guess.
- Prefix duplicate parameter names with the segment name.
- Secrets stay in configuration.
- CAPTURE: names persist across segments. The build fails if a used name was not captured earlier. Conflicting captures are flagged.
- LOGIC steps travel with their source segment.

## Parameters and loops (later slices)
- Flow-level parameter set, with optional linking across segments.
- Loops are defined on a step range in `flow.json`. SESSION mode loops a self-contained block. OUTLINE mode loops the whole flow. A loop that includes login or Forms launch is refused.
- Reuse `Parameterizer`.

## Biggest risk
Cutting a Forms recording at an arbitrary step: the screen state at the cut may not match what the next segment expects.
Spike first: merge two real recordings by script, replay once, record the result.

## Slices
0. Spike: merge two real segments and replay (no UI).
1. Recording-to-feature link (see below).
2. `FlowBuilder` with unit tests (merge, connection checks, capture checks).
3. `flows/` store and `flow/*` routes in `UiServer`.
4. Flows section in `index.html`.
5. Flow parameters.
6. Flow loops.

## Recording-to-feature link (slice 1)
Today promote copies a recording into `src/test/resources/features/` and the only tie is the `@flow:<slug>` tag. Nothing stored says which feature came from which recording, so they drift apart when either changes.
- At promote time, record `{recording, feature, scenario, recording revision}` in `project-meta.json` (or a file next to it). For an appended scenario the link is recording to scenario, not to the whole file.
- Uses: stale warning when a recording is re-recorded or edited after promote; run result per recording; warning before rename or delete; the same link a flow needs for its built feature and its reverse "used by" list.
- Placed after the spike so it is not built if flows change shape.
- To check first: how the `@flow:<slug>` tag behaves when a recording is appended to an existing feature.

## Revisions and standalone export (decided)
- "Export flow as standalone" is in scope. The export holds the built recording, feature, page classes and a copy of the source segments, so it runs with no link to the project's other recordings.
- Revisions follow the same workflow the project uses today for features (`Revisions`) and recordings (`Rerecord` backups):
  1. Start a revision: copy `flows/<name>/flow.json` to a working copy under `recordings/revisions/` (derived, git-ignored). The live flow is untouched.
  2. Edit the working copy (add, remove or reorder segments, change ranges) and build it to try it.
  3. Promote: write it as the next version (`<name>_v2`) without overwriting anything. The previous version can be retired to `.ta-profile/trash/` so both do not run twice.
  4. Restore: take any earlier version back from its backup, as `record/restore` does for recordings.
- Each build records which `flow.json` version it came from.
- Hand edits to the built recording are not allowed. To edit it by hand, use "Detach": the flow becomes a plain recording (no recipe, no stale marking) and the normal recording revisions apply.

## Links from a flow
- **To recordings:** each segment links to its source recording and step range (opens the recording at that step). A missing or changed source shows as stale.
- **From recordings (reverse):** a recording lists the flows that use it, so changing or deleting it warns which flows are affected.
- **To the project:** the flow is listed in the project's items and `project-meta.json` (creator, dates), and is included in project export.
- **To runs:** "Run flow" starts the normal run job for the built feature. The flow keeps its last run result and links to the report (through the `@flow:<slug>` tag the feature already carries). Run history per flow version shows which version passed.
- **To the built output:** links to the generated feature and page classes.

## Diagram editor and control flow (decided direction)
- The Flows section edits `flow.json` as a diagram, built by hand in SVG (no library). The diagram is a view of `flow.json`. It stores no layout, and every edit writes `flow.json`. The plain list view stays as a fallback.
- Node types: `segment` (recording + step range), `if` / `else`, `foreach` (over a CSV or Examples table), `while` / `until` (with a mandatory max-iterations and timeout), `capture`, `set` (variable), `wait`, `stop` / `fail`, `logic` (a hand-written step), and `group`.
- Structured blocks only, as in UiPath Sequence: blocks nest, and there is no free `goto`. This keeps `flow.json` a tree. Round-trips between the diagram and the file stay lossless. Every loop or branch has one entry and one exit.
- Conditions read from: captured values and variables, the current data row, and the screen (an OAF element is present or has some text, a Forms field has a value, read through the agent snapshot). Each condition type is a separate, tested step.
- `flow.json` carries a `version` field and typed nodes from the first slice. Early flows contain only `segment` nodes, so adding control flow later needs no migration.
- **Runtime consequence (the real cost):** Cucumber scenarios are linear and cannot branch or loop. Control flow needs a flow runner (interpreter). The generated feature has one step, `When I run the flow <name>`. The runner walks the tree and replays each segment through the existing generated page code. This replaces "build output is a normal recording with a flat step list" for flows that use control flow. Flows with only segments can still compile to the flat form.
- Reporting: each branch taken and each loop iteration appears as its own sub-step in the report, with its data row.
- Safety: a loop must never wrap login or Forms launch. Every `while` has an iteration cap. A condition that cannot be evaluated (the screen is not there) fails the run with a snapshot and does not take a default branch.
- Risks: Forms screen state at branch points, and both branches must leave the screen in a state the next segment accepts (the connection check runs per branch and flags a mismatch).
- Standalone export, revisions and stale marking work as above, because `flow.json` is still the single source.

## Scenarios, exceptions and suggestions (decided direction)
This is a testing tool, so a flow is judged by what it reports and how it fails, not only by what it replays.

**Scenarios**
- A flow is one Cucumber scenario (or a Scenario Outline when it has a data table). Each flow, branch and loop iteration is a sub-step of that scenario in the report, so pass/fail and screenshots stay per step, as today.
- The flow runner reuses the existing hooks: `ScenarioContext`, `CapturedValues`, `Decisions`, `RunStopSignal` (the Stop button must stop the flow between nodes), and the report/audit screenshots.
- A data-driven flow gives one result per row, with the row in the name. A failing row does not hide the other rows (see "continue" below).

**Exception handling nodes (UiPath-style)**
- `try` / `catch` / `finally`: a `try` block with a `catch` branch for chosen failure categories (element not found, application error message, timeout, data problem) and a `finally` branch for cleanup (for example close the window, log out).
- `retry`: re-run a block up to N times with a wait, only for categories marked as retryable (never for assertion failures).
- Loop exits, all structured (no goto): `break` (leave the loop), `continue` (next iteration), `exit flow` with status pass, fail or skipped.
- Per-node `on error`: `fail flow` (default), `skip this iteration`, `break loop`, or `run catch`. The default is always fail, so a flow never hides an error by itself.
- A failed assertion is never caught by `catch` unless the author names it. An assertion failure stays a test failure.
- Loop exit conditions: max iterations (mandatory), `until` condition, "no more data rows", and "N consecutive failures" (stops a loop that is clearly broken instead of repeating the error 200 times).
- Cleanup (`finally`) runs after Stop or failure when possible, so a half-finished Forms session does not block the next run.

**Suggestions (reuse what exists)**
- When a node fails, `FailureDiagnoser` (rules) and `FailureAnalyst` (optional local or Copilot model, a suggestion only) classify it. The category is `LOCATOR_DRIFT`, `APPLICATION_ERROR`, `TEST_DATA`, `ENVIRONMENT`, `PROBABLE_DEFECT` or `UNKNOWN`.
- The flow turns that diagnosis into a proposed flow change, shown in the diagram on the failed node and never applied on its own:
  - application error message or intermittent timeout: "wrap in `retry`" or "add a `catch` that records the error and continues";
  - a loop failing the same way on every row: "add a `break` after N consecutive failures";
  - locator drift: "re-record this step range" (opens the existing re-record for that segment);
  - missing data: "skip rows with an empty value" or "add a data check before the segment".
- The author accepts a suggestion with one click. It then edits `flow.json` like any manual edit (and creates a revision as above). Suggestions from a model are labelled as such and never change an assertion.
- The failure history in `.ta-profile/` (the learning store) feeds the suggestions, so a step that failed the same way before is flagged when it is added to a flow.

**Consistency with earlier sections**
- "Flow-level loops and CSV data (later slices)" in Non-goals and "Parameters and loops" refer to the same loop nodes as above. The nodes are the single model. The `Parameterizer` SESSION and OUTLINE modes are the simple cases of `foreach`.

## Robustness (decided direction)
No design removes all later work. The aim is to fix now what is costly to change later, and keep the rest additive.

### Decide first (costly to retrofit)
1. **Versioned `flow.json` with migrations.** A `version` field, plus one small migrator per version bump. Old flows and exports must open after a format change.
2. **Stable node IDs.** Every node has an ID that never changes on reorder or edit. Run history, suggestions, links, and report sub-steps use the ID, not a line number.
3. **Typed variable scope.** Scopes: flow, loop iteration, segment. Types: text, number, date, boolean. Types make conditions such as `PO total > 1000` safe.
4. **One small expression language** for conditions and `set`, built on the existing `Expressions` class. No arbitrary Java.
5. **Secrets by reference only.** The flow file, export, report and screenshots never hold a secret value. Captured values and screenshots need an explicit mask rule.
6. **Idempotency and cleanup contract.** A segment declares what it creates (for example a PO). The framework warns when a retry or re-run could create a duplicate, and `finally` knows what to clean up.

### Build into the first usable slices
7. **Validation before run ("Check flow").** Finds missing captures, unknown variables, a loop without a cap, a loop around login, and segments whose screens do not connect. Runs on save and before every run.
8. **Run records.** Per run: flow version, data row, node path taken, captured values (masked), and diagnosis. This makes failures reproducible and trends visible.
9. **Resume.** After a failure in a data-driven flow, resume from the failed row, or retry only the failed rows.
10. **Timeouts at every level:** node, flow, and data row. A hung Forms screen must not hold the single job slot.
11. **Dry run.** Walk the tree without touching the application, to show which branches and iterations would execute for given data.
12. **Flaky tracking.** Count pass and fail per node over time. A node that passes only on retry is flagged, not hidden.

### Safe to add later (no rework if 1-6 are done)
- Sub-flows: a reusable flow called from another with parameters.
- Parallel branches (likely OAF only, since Forms needs one desktop per job).
- Scheduling and CI submission (the parked background agent item).
- Diff view between flow versions.
- Import and export between projects, and a flow template library.
- Permissions and an audit log of who changed a flow (only if several people share a project).

### Process safeguards
- **Contract tests:** a small fixed set of flows (linear, if, loop, try/catch) run against `mock-oaf` on every build, so the interpreter stays correct as node types are added.
- **Golden-file tests:** a given `flow.json` always builds the same output, so a refactor shows as a diff.
- **Spike results** are written into this note, so the design rests on measurements.

### Deliberately excluded
A free-form goto, user-written scripting inside nodes, and a separately stored visual layout. Each weakens the lossless diagram-to-file round trip, which the design depends on.

## Decisions (confirmed)
- **Runtime:** the interpreter (flow runner) is the model for flows with control flow. Segment-only flows may still compile to a flat feature.
- **Errors:** `catch` can handle every kind of error. `retry` applies by default to element not found, timeout and application error message. Assertion failures can be caught but are not retried by default.
- **Suggestions:** an accepted suggestion always applies to a revision of the flow, never straight to the live flow.
- **Stale flows:** rebuild only on request.

## Slices (updated, replaces the list above)
0. Spike: merge two real segments and replay (no UI). Write the result into this note.
1. Recording-to-feature link.
2. `FlowBuilder` with unit tests (merge, connection checks, capture checks); versioned `flow.json`, stable node IDs, typed variables, expression language.
3. `flows/` store and `flow/*` routes in `UiServer`; "Check flow" validation.
4. Flow runner (interpreter) with run records, timeouts, dry run and resume; `When I run the flow <name>` step.
5. Flows section and diagram editor in `index.html`.
6. Exception nodes (try/catch/finally, retry, break, continue, exit) and loop exits.
7. Parameters and CSV loops (the same loop nodes as above).
8. Suggestions: diagnosis to a proposed change on a revision; flaky tracking.

Non-goal "flow-level loops" now means slice 7, not never.

## Open questions
- Which real recordings to use for the spike? (Needed before slice 0.)
