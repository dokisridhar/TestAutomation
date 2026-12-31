# AGENTS.md

This repository automates tests for Oracle applications with Cucumber BDD on Java 26 (minimum 17; the code targets 17): Oracle E-Business Suite R12.2 (OAF via Playwright, Oracle Forms via OculiX), and Oracle Fusion Applications (web only, via Playwright). Fusion support is planned to grow; today it has the application profile and the sign-in page. Design new shared code so it does not assume EBS. The application is selected with `app.id` (`ebs` or `fusion`; profiles in `src/main/resources/apps/`).

## Libraries

Versions are set in `pom.xml`; the full table is under "Dependency versions" in `README.md`.

- Web: Playwright for Java 1.66.1 (installed Chrome or Edge). Selenium and Appium have been removed.
- Oracle Forms: OculiX 4.0.0, plus the project's own Java 8 Forms agent.
- Tests: Cucumber 8.1.0 (JUnit Platform engine, PicoContainer), JUnit 5.14.4.
- Data and reports: Apache POI 6.0.1 (Excel data files), Gson 2.15.0, Jackson 3.3.1 (test scope).
- AI (optional, off by default): GitHub Copilot SDK for Java 2.0.16, or a local Ollama model over HTTP.
- Logging: SLF4J 2.0.20 with Logback 1.6.10.

## Current instruction

Look only for **major technical roadblocks**. A major roadblock is something that stops the work and cannot be solved with a sensible default. Examples:
- The build or tests cannot run (missing dependency, incompatible JDK or architecture, broken toolchain).
- A required system is unreachable (EBS, browser, Java Web Start, desktop access).
- The task cannot be done within the technology or permissions available.

When you hit one, stop and report it. Say what is blocked, the evidence, and the options.

Do not raise or enforce anything else: style, conventions, process, naming, documentation, or checklists. Use your own judgment for the rest.

## Standing rule: change only `tools/assistant`

From now on, make changes only inside the `tools/assistant/` folder. The rest of the repository, including the Cucumber and framework code under `src/` and `pom.xml`, works and must not be edited. Reading and running that code is fine. If something cannot be done without changing it, stop and say so instead of editing it. Edit a file outside the folder only when asked to by name.

## Standing rule: logic is generic

Write only generic logic. No code is specific to one page, form, button, field, responsibility or business object. What differs between them belongs in data (skills, notes, settings), not in code. When you find specific code, make it generic. Code outside `tools/assistant` is still changed only when asked (see above): report it there instead.

## Standing rule: a change does not break earlier use

When code is changed, what worked before must still work: every other skill and workflow, saved samples, earlier runs in History and the other ways of using a page. A change made for one skill (such as sales orders) is checked against the others (such as requisition to AutoCreate PO) before it is called done: run the self-test, read and plan a saved request of each skill and workflow affected, and say which were checked and which were not.

## Standing rule: recording, step phrases and playback stay in sync

Every feature that works through the Forms agent must be done on all of these in the same change:

1. **Recording.** The agent reports what is needed (`FormsAgent`), and `FormsRecorder`, `RecordingAnalyzer` and `RecordingGenerator` write the step the user meant, not a raw click that cannot be replayed.
2. **Cucumber phrase.** A step definition for exactly the wording the generator writes.
3. **Playback.** Both the feature run (step definition) and the step-by-step replay (`PrefixReplayer`) do it; `Rerecord.describe` names it.
4. **Sample.** An entry in `SAMPLES` in `src/main/resources/ui/index.html` for every phrase (self-test and diagnostic steps excepted).
5. **Tests.** Recorded events to step text, and every phrase has a sample (`StepSyncTest`).

## Standing rule: every navigation jump has a Back button

Whenever a button, link or the program moves the person to another screen, that screen shows a Back button to the previous one. This applies to any page, including ones added later.

## Standing rule: GUI changes fit the page height

Review every GUI change so that it does not exceed the page height. If it does, adjust the layout professionally (for example, long content scrolls inside its own panel, or is made more compact), so that no one has to scroll the page to reach a control.

Any navigation (Back, Next and the like) placed below the content is also available above it.

## Standing rule: every button shows it is working

A button that starts work shows it at once (spinner, and words saying what is being done when it takes more than a moment) and takes no second click until the work ends, including work that goes on in the background after the request returns. This applies to every page and to buttons added later. In `tools/assistant/gui.html` it is automatic when the `onclick` handler returns its promise, and `JOBS` lists the requests that start background work.

## Standing rule: show progress

Before each command, test run or live action against EBS or the browser, say in plain words what is being done and why. Afterwards, say what happened.

- When something is run again, say so first: which attempt it is, what failed or is still unknown, and what is different this time.
- Run long or repeated work one attempt at a time, not in a silent loop, and report each result before starting the next.
- If the same failure happens twice, stop and report it instead of trying again.

## Standing rule: macOS first, and written for Windows too

Every feature is built to work on macOS first, and is developed for Windows in the same change: no macOS-only call, path, script or default without its Windows counterpart (a `.sh` script has a `.cmd`). Windows cannot be tested right now; that comes later. Until then, say what has not been run on Windows and add it to the list below.

Not yet run on Windows:
- The assistant (`tools/assistant`): bringing Forms to the front (`WindowFront`), starting the browser, `gui.cmd`, `run-unattended.cmd` (`Unattended.java`), the default model, screen positions under display scaling.
- The control panel's **Assistant** button.
- The assistant's online indicator and reuse of the open browser tab after a restart.
- Verified plans in the assistant (`Verified.java`, the verdict after a run, reuse of a verified request).
- The assistant's audit report (`Report.java`, History > **Audit report**) and the **Saved plans** tab.
- The assistant's **Sample request** button on the Skills page (`Example.java`).
- The Forms agent reading the status bar (`STATUS` lines in `FormsAgent.java`).
- The Forms agent `INSPECT` command and `tools/assistant/Inspect.java`.
- The Forms agent pressing toolbar buttons and list entries by name (`TOOLS`, `CLICK` fallback) and the short name of a list's Find box; recording and replaying those presses; reading a flexfield pop-up as a window.
- The Forms agent reading trees and grids (`TREE`, `CELL`) and pressing, recording and replaying their entries and cells.
- The assistant's `upload` step: a page Forms opens in another browser is brought to the assistant's browser only on macOS.
- The assistant's data file run (`Batch.java`, Saved plans > **With data file**).
- The assistant setting and checking a Forms tick box (`set` with yes or no), which clicks it on screen.
- The assistant recording drop-down choices, tick boxes and table lines, and recording and replaying position clicks, drags and scrolling.

## TO DO

Not started. Build only when asked.

- **Seal the audit report (assistant).** Today the report (`tools/assistant/Report.java`) is built from the run folder's files and cannot show whether they were edited. The Cucumber reports are not sealed either.
  1. When a run ends, write `seal.json` in its run folder with a SHA-256 fingerprint of every file (log, screenshots, actions, video).
  2. When the tester gives a verdict, add a second seal for it.
  3. Chain the seals, each including the previous one, so a removed or replaced run shows up.
  4. In the audit report, recheck the files and print "Unchanged since the run" or "Changed" with the file name, and one short seal code. Older runs show "Not sealed".
  - A seal kept only on the tester's computer can be redone after an edit. For audit evidence the seal code must also be kept where the tester cannot change it: sent to the auditor or attached to the test ticket (nothing to build), appended to a write-once or team-controlled location, or a trusted timestamp service (only the fingerprint is sent). Ask the auditors which is enough.
  - Sealing the Cucumber report means changing framework code under `src/`; do it only if asked.

## Status

This file will be rebuilt later. Until then, "Current instruction" and the standing rules are the only instructions.

## Plans

Parked plans (background agent, data loader, step probe, flows) are in `README.md` under "Roadmap" and "Design notes: Flows".

## Testing the live Forms applet (standing rule)

To test or debug anything against the live Oracle Forms applet, use the **probe through the Java agent**. Do not guess from screenshots, OCR or OculiX images first.

- **What the agent is.** `src/agent/java/.../FormsAgent.java` (Java 8 bytecode) is attached to the Forms client JVM by `core/forms/FormsAgentClient` (JDK Attach API). It answers over a loopback socket. Every request starts with a random per-session token that only the attaching process knows (the `.port` file in `target/forms-agent/` holds just the port). So talk to it through `FormsAgentClient`, not with a separate socket script.
- **Commands.** `PING`, `INFO` (Java version and vendor of the Forms JVM), `SNAPSHOT` (every window and component: label, kind, value, enabled), `BOUNDS`, `FOCUS`, `CLICK`, `TYPE`, `KEY`, `WHEEL`, `KEYS+/-` (recording). Read-only first: `snapshot()`, `info()`, `windowBounds()`.
- **Discover the client (the "probe").** Run the `@probe` scenario (`src/test/resources/features/probe_client_discovery.feature`) from the GUI ("Discover client", `JobManager.Kind.PROBE`) or with `-Dcucumber.filter.tags=@probe`. It logs in, opens a form, and runs `ClientProbe`. It writes the Java and launcher facts and the learned components to `.ta-profile/`. `probe.snapshots` (default 3) sets how many snapshots it takes.
- **Before you test.** Check that EBS is reachable, the Forms applet is open and logged in, and the test JVM is a JDK that runs as the same OS user (and the same elevation on Windows) as the Forms client. `forms.agent.enabled=true` is required. If attach fails, report it as a roadblock.
- **How to test a step.**
  1. Take a fresh `snapshot()` and find the target by window and label. Note its kind, value and enabled state.
  2. Do the action (`forms.agent.act.type`, `.click` and `.key` control which actions go through the agent; the defaults are in `config.properties`). Take another snapshot and compare. Typed values are verified by reading the field back.
  3. For poplists use `PopListChooser`. The agent does not list a poplist's items, so confirm items only by cycling, and restore the original value afterwards.
  4. Keep the decision lines (`DECISION ...` log output) from the run. They show which layer (agent, image, OCR, vision, key, position) acted.
- **Limits.** Never run it from a second JVM on the same Forms window while a run or recording is active (one job at a time, and Forms takes the mouse and keyboard). Do not log credentials or full snapshots that hold business data. The planned `StepProbe` (see the README roadmap) will wrap this flow into one call.
