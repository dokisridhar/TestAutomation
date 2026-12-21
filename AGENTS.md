# AGENTS.md

This repository automates Oracle E-Business Suite R12.2 tests (OAF via Selenium, Oracle Forms via SikuliX) with Cucumber BDD on Java 17.

## Current instruction

Look only for **major technical roadblocks**. A major roadblock is something that stops the work and cannot be solved with a sensible default. Examples:
- The build or tests cannot run (missing dependency, incompatible JDK or architecture, broken toolchain).
- A required system is unreachable (EBS, browser, Java Web Start, desktop access).
- The task cannot be done within the technology or permissions available.

When you hit one, stop and report it. Say what is blocked, the evidence, and the options.

Do not raise or enforce anything else: style, conventions, process, naming, documentation, or checklists. Use your own judgment for the rest.

## Previous rules

The earlier rules, roles, skills and Definition of Done are archived in `docs/AGENTS.legacy.md`. They are **not in force**. Ignore them unless the user asks you to restore them.

## Status

This file will be rebuilt later. Until then, the section above is the only instruction.

## TODO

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
