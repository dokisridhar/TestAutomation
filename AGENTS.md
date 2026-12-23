# AGENTS.md

This repository automates Oracle E-Business Suite R12.2 tests (OAF via Selenium, Oracle Forms via SikuliX) with Cucumber BDD on Java 17.

## Current instruction

Look only for **major technical roadblocks**. A major roadblock is something that stops the work and cannot be solved with a sensible default. Examples:
- The build or tests cannot run (missing dependency, incompatible JDK or architecture, broken toolchain).
- A required system is unreachable (EBS, browser, Java Web Start, desktop access).
- The task cannot be done within the technology or permissions available.

When you hit one, stop and report it. Say what is blocked, the evidence, and the options.

Do not raise or enforce anything else: style, conventions, process, naming, documentation, or checklists. Use your own judgment for the rest.

## Standing rule: recording, step phrases and playback stay in sync

Every feature that works through the Forms agent must be done on all of these in the same change:

1. **Recording.** The agent reports what is needed (`FormsAgent`), and `FormsRecorder`, `RecordingAnalyzer` and `RecordingGenerator` write the step the user meant, not a raw click that cannot be replayed.
2. **Cucumber phrase.** A step definition for exactly the wording the generator writes.
3. **Playback.** Both the feature run (step definition) and the step-by-step replay (`PrefixReplayer`) do it; `Rerecord.describe` names it.
4. **Sample.** An entry in `SAMPLES` in `src/main/resources/ui/index.html` for every phrase (self-test and diagnostic steps excepted).
5. **Tests.** Recorded events to step text, and every phrase has a sample (`StepSyncTest`).

## Previous rules

The earlier rules, roles, skills and Definition of Done are archived in `docs/AGENTS.legacy.md`. They are **not in force**. Ignore them unless the user asks you to restore them.

## Status

This file will be rebuilt later. Until then, "Current instruction" and the standing rules are the only instructions.

## TODO

### Background agent (main run mode)

The background agent is the **main way to run tests**. The local GUI run (foreground, loopback only, one job at a time through `JobManager`) stays as the developer and recording mode. Findings from review: the web tier is now Playwright (`core/web/DriverManager`, `browser.headless`, default `false`), so OAF can already run headless; Forms (SikuliX) needs a real, logged-in desktop session and cannot run headless. `JobManager` has `Kind { NONE, RUN, PROBE, RECORD }` and allows one job at a time; `UiServer` binds to loopback only with a session token.

Plan:

1. **Headless web runs.** Prove a full OAF `@Smoke` run with `browser.headless=true` under Playwright, including `.jnlp` download and the `jnlps://` hand-off to Forms. If the hand-off needs real Chrome with a visible desktop, record that as the Forms limit below.
2. **Worker agent.** Add a headless `core/agent` service (`AgentMain`) that runs on a VM or host, accepts a job (`RunRequest`: tags, feature, app id, environment), runs it through `RunOrchestrator`, and exposes start, status, live log, report and stop. It runs one job at a time per desktop. Reuse `JobManager`, `JobLog` and `ReportAssembler`; do not copy them.
3. **Remote access and security.** The worker listens beyond loopback only when asked (`agent.bind`, `agent.port`). It requires a token (or mTLS), validates input with `MavenCommand`, never returns credentials, and takes credentials only from environment variables or `config.local.properties` on that machine.
4. **Controller.** Add a queue and worker registry (worker name, URL, tags such as `web`, `forms`, `scale200`, `java8`). The controller sends each job to an idle matching worker, shows all workers and runs in the GUI, and merges reports into one view. Several workers give parallel runs; there is still one job per desktop.
5. **Forms workers.** Run each on its own VM or user session with a fixed resolution, scale, Java 8 and an auto-login desktop (RDP or VNC kept alive). Anchors must come from the same profile (`AnchorProfile`). This is the only way to run Forms away from the developer's screen. On the developer's own machine Forms steals the mouse and keyboard and cannot be a background run.
6. **Scheduling and CI.** Allow runs by command line (`java -jar ... agent submit --tags @Smoke --worker web-1`), by schedule, and from CI. Retention of reports and logs per run id. Reuse the existing retry and learning behaviour (`RetryPolicy`, `.ta-profile/`) per worker.
7. **Make recordings dynamic.** On promote, turn typed literals of a recording into named parameters and a `Scenario Outline` with an `Examples` table or CSV, so one recording can run for many data sets across workers (shares work with the data loader item below).
8. **Smoke test.** Start a worker and a controller, submit `@selftest` against `mock-oaf` headless, check status and report, then stop only the processes started.

Open decisions for the user: where the VMs live (local, cloud), whether Forms runs are required in the background or only web, and the authentication method between controller and workers.

### Data loading (UI-driven loader, for screens with no API or interface table)

Deferred until the current test-automation option has been streamlined. Plan:

1. Generalize `core/data/ItemQueryData` and `ItemQueryRun` into `LoadData`, `LoadValidator` and `LoadResult`, with unit tests.
2. Add `core/load/LoadRunner`: one login, then one row per recorded-flow replay. After each save, read the status bar or page message. Write a result CSV. Support resume, stop after N errors, throttling and a row limit.
3. Add `Kind.LOAD` to `JobManager`, to reuse the live log, Stop button and one-job-at-a-time guard. Prove it end to end on `src/test/resources/mock-oaf` before using EBS.
4. Store loader definitions in `loaders/<name>/` (`loader.json` with the flow, columns, success and error checks, plus `template.csv`). Turn the typed values of a recorded flow into named parameters; a step such as `When I load row <n> of loader <name>` fills them (keep rows out of the feature file).
5. Add a **Data load** tab in `ui/UiServer` and `index.html` with `/api/load/*` routes: validate (dry run), pilot N rows, full load, download the result CSV, retry failed rows only.
6. Add safety checks: an allowed-environments config flag (such as `load.allowedEnvs=dev,uat`), a confirm dialog that shows the target connection, an audit log, and an existence check for idempotency.
7. Add the Forms (SikuliX) variant for a screen with no API. It runs serially, depends on image anchors, and needs a dedicated desktop.

Prefer interface tables, APIs, WebADI, SQL*Loader or FNDLOAD wherever they exist. Use the UI loader only as a last resort and for low volumes. Load testing (Gatling or JMeter at protocol level) is a separate track and not part of this loader.

### Step probe (verify Forms steps against the live applet)

Parked idea. Today only `PopListChooser` reads the applet back after acting. Generalize that into one `StepProbe` so any Forms step can be checked against the open applet through the Forms agent (`FormsAgentClient` snapshot). Plan:

1. Add `core/forms/StepProbe`. It resolves a step's target (window, label, kind) against a fresh snapshot and reports: found (kind, current value, enabled), not found (closest labels and open windows), wrong kind (for example `chooses` on a text field), ambiguous (several elements with the label), or blocked (disabled element, or a modal window in front).
2. After an action, read the value back: typed values, poplist choices (reuse `PopListChooser`), and window open or close for clicks.
3. **"Test this step" button in the GUI step editor.** Runs only the selected step against the open applet (reuse `PrefixReplayer` single-step replay) and shows pass or fail plus what the applet showed before and after. This is the main use.
4. **Pre-check and post-check on every Forms step in a normal run.** Fail at once with the snapshot detail when the target is missing, instead of a vague error later (as with the "Add To" poplist case). One snapshot per step.
5. Optional later: a read-only "Check steps" for a whole feature. Steps for windows that are not open yet cannot be resolved, so mark them "window not open yet".
6. Optional: a read-only step such as `in Forms the "Action" list of "AutoCreate Documents" shows "Create"`.

Limits: the agent does not expose a poplist's items, so items can only be confirmed by cycling (restore the value afterwards, and only in "Test this step"). OAF steps would need a separate Playwright-based version.

Still to confirm: the Document Type and Grouping fixes in a full flow run, a live recording test of `PopListWatcher`, and which other poplists (such as "Approved" at step 40) to convert to `chooses` steps.

### Testing the live Forms applet (standing rule)

To test or debug anything against the live Oracle Forms applet, use the **probe through the Java agent**. Do not guess from screenshots, OCR or SikuliX images first.

- **What the agent is.** `src/agent/java/.../FormsAgent.java` (Java 8 bytecode) is attached to the Forms client JVM by `core/forms/FormsAgentClient` (JDK Attach API). It answers over a loopback socket. Every request starts with a random per-session token that only the attaching process knows (the `.port` file in `target/forms-agent/` holds just the port). So talk to it through `FormsAgentClient`, not with a separate socket script.
- **Commands.** `PING`, `INFO` (Java version and vendor of the Forms JVM), `SNAPSHOT` (every window and component: label, kind, value, enabled), `BOUNDS`, `FOCUS`, `CLICK`, `TYPE`, `KEY`, `WHEEL`, `KEYS+/-` (recording). Read-only first: `snapshot()`, `info()`, `windowBounds()`.
- **Discover the client (the "probe").** Run the `@probe` scenario (`src/test/resources/features/probe_client_discovery.feature`) from the GUI ("Discover client", `JobManager.Kind.PROBE`) or with `-Dcucumber.filter.tags=@probe`. It logs in, opens a form, and runs `ClientProbe`. It writes the Java and launcher facts and the learned components to `.ta-profile/`. `probe.snapshots` (default 3) sets how many snapshots it takes.
- **Before you test.** Check that EBS is reachable, the Forms applet is open and logged in, and the test JVM is a JDK that runs as the same OS user (and the same elevation on Windows) as the Forms client. `forms.agent.enabled=true` is required. If attach fails, report it as a roadblock.
- **How to test a step.**
  1. Take a fresh `snapshot()` and find the target by window and label. Note its kind, value and enabled state.
  2. Do the action (`forms.agent.act.type`, `.click` and `.key` control which actions go through the agent; the defaults are in `config.properties`). Take another snapshot and compare. Typed values are verified by reading the field back.
  3. For poplists use `PopListChooser`. The agent does not list a poplist's items, so confirm items only by cycling, and restore the original value afterwards.
  4. Keep the decision lines (`DECISION ...` log output) from the run. They show which layer (agent, image, OCR, vision, key, position) acted.
- **Limits.** Never run it from a second JVM on the same Forms window while a run or recording is active (one job at a time, and Forms takes the mouse and keyboard). Do not log credentials or full snapshots that hold business data. The planned `StepProbe` (above) will wrap this flow into one call.
