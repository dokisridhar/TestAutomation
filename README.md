# Oracle EBS and Fusion Test Automation Starter

A starter test automation framework for **Oracle E-Business Suite, Oracle Fusion Applications and other applications**. Assists in building automated tests with AI agents, runs those tests, and then generates a report (like the one below) showing all tests ran successfully. Meant for Oracle E-Business Suite and Oracle Fusion, but could be used for anything. It is capable of working with webpages AND desktop applications, unlike most other off-the-shelf frameworks. 

![demo-pic](docs/demo-image.png)

[View Sample Report](docs/example-cucumber-html-reports/index.html)

## Contents

- [Overview](#overview)
- [Getting started](#getting-started)
- [Java versions](#java-versions)
- [Running tests](#running-tests)
- [Configuration](#configuration)
- [Oracle Forms](#oracle-forms)
- [Forms anchors](#forms-anchors)
- [Adding a new test](#adding-a-new-test)
- [Project layout](#project-layout)
- [Troubleshooting](#troubleshooting)
- [Roadmap](#roadmap)
- [Design notes: Flows](#design-notes-flows)
- [History](#history)

## Overview

```mermaid
flowchart LR
  Feat["Gherkin Features\n(*.feature)"] --> Runner["Cucumber + JUnit 5\n(RunCucumberTest)"]
  Runner --> Steps["Step Definitions\n(LoginSteps / SelfTestSteps)"]
  Steps --> Web["OAF Web Tier\n(Playwright Page Objects)"]
  Steps --> Forms["Oracle Forms Tier\n(OculiX + Keyboard)"]
  Web -->|".jnlp download"| Jnlp["JnlpLauncher\n(OpenWebStart / JRE 8)"]
  Jnlp --> Forms
  Web -->|"Pre-click PNG"| Audit["AuditScreenshotManager"]
  Forms -->|"Pre-action PNG"| Audit
  Runner -->|"cucumber.json"| ReportGen["ModernHtmlReportGenerator"]
  Audit --> ReportGen
  ReportGen --> Bundle["Portable HTML Report\n(index.html + images/)"]
```

| Component | Location | What it does |
|-----------|----------|--------------|
| **Cucumber Tests (Features)** | [`src/test/resources/features/`](src/test/resources/features/) ([`ebs_login.feature`](src/test/resources/features/ebs_login.feature), [`selftest_oaf_mock.feature`](src/test/resources/features/selftest_oaf_mock.feature)) | Plain-English Gherkin scenarios (`Given`/`When`/`Then`) defining business flows without UI mechanics. |
| **Cucumber Runner & Step Definitions** | [`RunCucumberTest.java`](src/test/java/com/centroid/testautomation/runners/RunCucumberTest.java) · [`stepdefs/`](src/test/java/com/centroid/testautomation/stepdefs/) | JUnit 5 (Jupiter + Platform Suite) + Cucumber 8 + PicoContainer glue that binds Gherkin steps to Page Objects and manages scenario hooks. |
| **OAF Web Tier (Playwright)** | [`pages/web/`](src/main/java/com/centroid/testautomation/pages/web/) · [`DriverManager.java`](src/main/java/com/centroid/testautomation/core/web/DriverManager.java) | Drives HTML/OAF pages (login, Home Page, responsibilities) in Chrome/Edge and silently downloads `.jnlp` files without browser security holds. |
| **JNLP Launcher (OpenWebStart / JRE 8)** | [`JnlpLauncher.java`](src/main/java/com/centroid/testautomation/core/forms/JnlpLauncher.java) | Auto-detects OpenWebStart or Oracle JRE 8 `javaws` (since Java 17 has no Web Start), launches the downloaded `.jnlp` immediately, and cleans up spawned Forms JVMs after the scenario. |
| **Oracle Forms Tier (OculiX)** | [`pages/forms/`](src/main/java/com/centroid/testautomation/pages/forms/) · [`OculixManager.java`](src/main/java/com/centroid/testautomation/core/forms/OculixManager.java) · [`BaseFormsPage.java`](src/main/java/com/centroid/testautomation/core/forms/BaseFormsPage.java) | Automates the thick-client Java Forms canvas using region-bounded visual anchor matching, keyboard-first `FormsKey` shortcuts, Java security prompt handling, and `FRM-`/`APP-` error detection. |
| **Forms Visual Anchors** | [`src/test/resources/images/forms/`](src/test/resources/images/forms/) | Cropped PNG reference images and `manifest.properties` (similarity thresholds, capture resolution, and 100% display scale metadata) used by OculiX to locate Forms windows and fields. |
| **Audit Screenshots** *(generated on run)* | [`AuditScreenshotManager.java`](src/main/java/com/centroid/testautomation/core/report/AuditScreenshotManager.java) · [`target/audit-screenshots/`](target/audit-screenshots/) | Captures a PNG before every click/keystroke (outlining web targets in red, skipping secrets) and on failures so reviewers can audit every action. |
| **HTML Report** *(generated after `./mvnw verify`)* | [`ModernHtmlReportGenerator.java`](src/main/java/com/centroid/testautomation/core/report/ModernHtmlReportGenerator.java) · [`target/cucumber-html-reports/index.html`](target/cucumber-html-reports/index.html) | Builds a portable, zippable Tailwind + DaisyUI report (`index.html` + `images/*.png`) with theme switching, Business view, and a keyboard-navigable screenshot walkthrough. |
| **Configuration** | [`config.properties`](src/test/resources/config.properties) · [`config.local.properties.example`](src/test/resources/config.local.properties.example) | Layered settings (JVM `-D` props → env vars → git-ignored `config.local.properties` → `config-<env>.properties` → defaults) with automatic password masking. |
| **Agent guide & desktop helper** | [`AGENTS.md`](AGENTS.md) · [`scripts/desktop-helper.sh`](scripts/desktop-helper.sh) | Instructions for coding agents, and a Java `Robot`/OculiX CLI for desktop inspection and cropping. |

Two applications are profiled, selected with `app.id` (or in the GUI header):

| Application | `app.id` | Tiers | Status |
|-------------|----------|-------|--------|
| Oracle E-Business Suite R12.2 | `ebs` (default) | Web (OAF) and Oracle Forms | Supported |
| Oracle Fusion Applications | `fusion` | Web only | Early: profile and sign-in page; the home check, error text and logout path are not yet verified against a signed-in session. More is planned |

It covers these tiers:

| Tier | Technology | How it is automated |
|------|-----------|---------------------|
| Web (EBS OAF and Fusion) – login, Home Page, responsibilities | Playwright for Java 1.66 (installed Chrome/Edge) | Page Objects in `pages/web/` |
| Oracle Forms, EBS only (Java Web Start / JNLP) | OculiX 4.0.0 + keyboard shortcuts | Page Objects in `pages/forms/`, visual anchors in `images/forms/<app>/` |
| Scenarios | Cucumber 8.1 BDD (JUnit 5.14) | Declarative `.feature` files |

Other features:
- **Audit trail.** A screenshot is taken before every click and keystroke. The clicked element is outlined in red. Screenshots are saved to disk and embedded in the HTML report.
- **HTML report.** `ModernHtmlReportGenerator` builds a dark-theme interactive report on `./mvnw verify` with step-by-step screenshot walkthroughs. A built-in Cucumber HTML report is also produced.
- **Coding-agent support.** `AGENTS.md`, a desktop helper tool (screenshot, crop, find, click, type, key), and an offline OAF mock for self-testing.

### How a test runs

```text
Feature file (.feature)
        |
        v
Cucumber + JUnit runner
        |
        v
Step definitions ------ shared per-scenario TestContext
        |
        v
Page objects
   |                 |
   v                 v
Playwright/Web     OculiX/Forms
   |                 |
   +------ JNLP -----+
        |
        v
Screenshots + Cucumber results
        |
        v
Portable HTML report
```

1. A scenario in `src/test/resources/features/` describes the behavior in business terms.
2. `RunCucumberTest` selects scenarios by tag (the default is `@selftest`, so a plain run never signs in to a real system).
3. Step definitions bind each Gherkin phrase to a Java method and delegate UI work to page objects.
4. Playwright handles browser screens. When a scenario opens an Oracle Forms function, the browser requests a JNLP file and the framework can launch it with OpenWebStart or a Java 8 Web Start launcher.
5. Forms page objects use OculiX image matching, bounded to the Forms window, and OCR where results need to be read.
6. Cucumber results, logs, screenshots, and an HTML report are written under `target/`.

For example, [po_item_search.feature](src/test/resources/features/po_item_search.feature) logs in, opens the Purchasing Item Search form, selects an organization, and checks that expected item identifiers appear in the results.

## Getting started

### Prerequisites

| Need | Why | Recommended |
|------|-----|-------------|
| **JDK 17+** (OpenJDK) | Runs the tests. The Maven build fails on older versions. The code targets Java 17; this project and CI run it on JDK 26. | [Eclipse Temurin 26](https://adoptium.net) |
| **Forms client launcher** | Java 17 and later have no `javaws`; the Forms client runs in its **own** JVM | [OpenWebStart](https://openwebstart.com) (OpenJDK-based). Oracle JRE 8 `javaws` works as a fallback. |
| **A JDK, not a JRE** (the JDK above) | The optional Forms UI agent attaches to the Forms JVM through the JDK Attach API (module `jdk.attach`) | Already covered by the JDK above |
| **OCR (Tesseract)** | Reads on-screen text when the Forms UI agent cannot answer. Only the copy bundled with OculiX is used; an installed Tesseract is ignored. | macOS: the bundled copy needs `brew install libpng jpeg-turbo libtiff`. Windows and Linux: not tested with the bundled copy; look for `Bundled Tesseract is unavailable` in the log if OCR does not work. |
| Chrome or Edge | OAF tier | Latest stable |
| An interactive desktop session | OculiX needs a real, unlocked screen | Windows is recommended for Forms runs |

You don't need to install Maven; `./mvnw` downloads it.

The offline `@selftest` needs only the JDK and Chrome or Edge. Live runs also need network access to the application, test credentials and, for Forms, a launcher, anchors and an unlocked desktop.

### Quick start

```bash
# 1. Compile and confirm every Gherkin step has glue code (no EBS needed)
./mvnw clean test-compile
./mvnw test -Dcucumber.execution.dry-run=true -Dmaven.test.failure.ignore=false -Dcucumber.filter.tags="not @wip"

# 2. Offline self-test of the web layer, JNLP download, audit trail and report (no EBS needed)
./mvnw verify -Dcucumber.filter.tags=@selftest

# 3. Configure EBS (never commit credentials)
cp src/test/resources/config.local.properties.example src/test/resources/config.local.properties
#    ...or: export APP_EBS_BASE_URL=https://ebs.example.com:4443 APP_EBS_USERNAME=SYSADMIN APP_EBS_PASSWORD=...

# 4. Run the live smoke suite (@Login + @PO)
./mvnw verify -Dcucumber.filter.tags=@Smoke            # without tags, only the offline @selftest runs
./mvnw verify -Dcucumber.filter.tags=@Smoke -Denv=uat  # loads config-uat.properties

# Run only JUnit unit tests, or only Cucumber with custom tags:
./mvnw test -Dtest="*Test,!RunCucumberTest" -Dmaven.test.failure.ignore=false
./mvnw verify -Dtest=RunCucumberTest -Dcucumber.filter.tags="@Smoke and not @wip"
```

On Windows, use `mvnw.cmd` and `scripts\desktop-helper.cmd`.

### The two-JVM model

```
 ┌───────────── Test JVM (OpenJDK 26) ─────────────┐        ┌──── Forms JVM (OpenWebStart / JRE 8) ────┐
 │ Cucumber → Page Objects → Playwright ─► Browser  │ .jnlp  │  Oracle Forms applet (frmall.jar)        │
 │                         → OculiX  ──► Screen ◄─┼────────┤  drawn on the desktop                    │
 └─────────────────────────────────────────────────┘        └──────────────────────────────────────────┘
```

OculiX only reads pixels and sends keystrokes, so the Forms JVM's version doesn't matter to the tests.

With `forms.agent.enabled=true` (default) a small read-only agent is also attached to the Forms JVM, so page objects can read real field values and window titles instead of OCR (see [Forms UI agent](#forms-ui-agent-optional-on-by-default)). It can also type and click for the tests (see the `forms.agent.act.*` settings); whatever it does not do goes through OculiX.

### Dependency versions

Versions are set in [`pom.xml`](pom.xml); this table is a reference (last reviewed 2026-12-24, checked against Maven Central). Update both together.

| Library | Version | Notes |
|---------|---------|-------|
| Playwright for Java | 1.66.1 | Latest stable |
| OculiX (`oculixapi`) | 4.0.0 | Maintained fork of OculiX; native OpenCV on Apple Silicon |
| Cucumber (java, junit-platform-engine, picocontainer) | 8.1.0 | Latest stable |
| JUnit 5 (BOM) | 5.14.4 | Latest 5.x used here; JUnit 6 (6.1.3) is a newer major version, not adopted |
| SLF4J | 2.0.20 | 2.1 is alpha only |
| Logback | 1.6.10 | Latest stable |
| Jackson databind (`tools.jackson.core`, test scope) | 3.3.1 | Cucumber JSON report |
| Gson | 2.15.0 | Latest stable |
| Apache POI (`poi-ooxml`) | 6.0.1 | Excel data files |
| `log4j-to-slf4j` | 2.26.1 | Routes POI logging to SLF4J; 3.0 is beta only |
| GitHub Copilot SDK (`copilot-sdk`, `copilot-sdk-runtime`) | 2.0.16 | `copilot` AI provider; the runtime jar is platform-specific, chosen by the Maven OS profiles |
| Netty BOM (override) | 4.2.22.Final | Security override for transitive Netty |
| commons-compress / commons-io / commons-beanutils / xmlgraphics-commons | 1.28.0 / 2.22.0 / 1.11.0 / 2.12 | Security overrides for OculiX transitives |
| commons-collections | 3.2.2 | Last release of this artifact |
| PDFBox / FontBox | 2.0.37 | Pinned on 2.x; 3.x is a major API change |
| maven-enforcer / compiler / surefire / dependency / exec plugins | 3.7.0 / 3.16.0 / 3.7.0 / 3.11.0 / 3.8.0 | Compiler plugin 4.0 is beta only |

## Java versions

| Part | Java version |
|------|--------------|
| Build and run the tests | **JDK 26** for this project and CI. JDK 17 is the minimum. |
| Compiled code | Targets Java 17, so it still runs on 17 |
| Forms client (applet) | Java 8, in its own JVM |
| Forms UI agent | Compiled for Java 8, because it runs inside the Forms client |

Maven uses the JDK in `JAVA_HOME`. If `JAVA_HOME` is not set, it uses the system's `java`, which on macOS is normally the newest installed JDK. Run `./mvnw -v` to see which one is in use.

### Changing the Java version

| To change | Do this |
|-----------|---------|
| One run (macOS, Apple Silicon) | `JAVA_HOME=$(/usr/libexec/java_home -v 17 -a arm64) ./mvnw verify` |
| Your terminal (macOS) | Add `export JAVA_HOME=$(/usr/libexec/java_home -v 26)` to `~/.zshrc` |
| Your terminal (Windows PowerShell) | `$env:JAVA_HOME = "C:\path\to\jdk-26"`, then `.\mvnw.cmd verify` |
| CI | Edit `java-version` in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) |
| Minimum version | In [`pom.xml`](pom.xml), change `maven.compiler.release` and the `requireJavaVersion` rule (with its message) together |

- The control panel scripts (`scripts/test-ui.sh` and `scripts\test-ui.cmd`) also use `JAVA_HOME`.
- Installing a newer JDK can switch you to it when `JAVA_HOME` is not set. Set `JAVA_HOME` to stay on 26.
- Leave the Forms agent's release at 8.
- CI runs on JDK 26 only. If others run the project on JDK 17, test that version too.
- Java 26 warns that a native library call used by OculiX will be blocked in a future release. If that happens, add `--enable-native-access=ALL-UNNAMED` to the JVM options of the tests and the control panel.

## Running tests

### Control panel (GUI)

Nobody needs the terminal. Start the panel once and use your browser:

```bash
scripts/test-ui.sh        # macOS / Linux
scripts\test-ui.cmd       # Windows
```

It opens `http://127.0.0.1:<port>/` (the address contains a one-time session token and only works on your own computer).

| Tab | What it does |
|-----|--------------|
| **Run tests** | Pick tags or click a tag from the feature list and press Run. Live log, Stop button, then the normal report. |
| **Project** | Overview of this project: counts, features with their scenarios and steps, page objects and step classes, whether the Forms agent is on. |
| **Discover client** | Logs in, opens Forms and finds out which Java and launcher the client uses and which screen components exist. Saved automatically; the tab shows the last discovery (time, windows and components surveyed) even after a restart. |
| **Record** | Opens a browser on EBS; you work as normal (web and Forms). Stop gives a draft feature, page objects and steps to review and add to the project. A red "● REC" badge shows in the recording browser, and a small always-on-top "● REC name (N events)" overlay shows on the desktop (needed for the Forms applet). The overlay has a **■ Stop** button that stops and saves the recording, over the browser and the Forms applet alike. Recordings can be renamed in the list. Passwords and secret-looking fields are never recorded. |
| **Report** | The same HTML report as `./mvnw verify`, with every attempt shown. |
| **Learned** | What was discovered (Java, launcher, component types) with its state; "Forget" makes the framework relearn an item. |
| **Settings** | EBS address, user name and password, saved in the git-ignored `config.local.properties`. The password is write-only. |

One job runs at a time (one desktop, one keyboard). If a run fails for a reason the framework can learn from, it learns it and reruns just those scenarios (at most 3 attempts, one retry per distinct thing learned). Real test failures are never rerun.

What survives a restart of the panel: the client profile, learned entries and last discovery summary (`.ta-profile/`), recordings (`recordings/`), and the last job's Live log (`.ta-profile/last-job.log`, cleared when the next job starts). All are git-ignored derived data.

### Running a scenario with a data file

In **Run tests**, press **With data file** next to a scenario and attach an Excel (`.xlsx`, `.xls`) or CSV file with a header row and one record per row. Map the columns to the typed fields, check the steps that repeat for each row, and run. Each further row starts a new record (Down, "Next Record") before the line steps; the steps after them, such as Commit, run once. The recorded feature is not changed: the run uses a generated copy in `target/data-run/`, and the mapping is saved under `src/test/resources/testdata/mappings/`. Pick a **group column** (any name; one containing "group" is picked for you) to make one document per value; without it the file makes one document. At most 200 rows.

Optional **responsibility** and **menu function** columns (function written as `Menu > Submenu > Function`, any depth; `->` also works) replace the recorded menu clicks for a group; blank cells keep the recorded ones.

Each group is its own scenario with its own sign-in. A status bar error after a line stops that group before Commit, and the next group still runs. Data runs are never retried automatically, and a group whose Commit was pressed is not offered for rerun. Results per row (result, saved, captured numbers, error) are shown in **Run tests**, and written to `data-rows.csv` and `data-rows.html` beside the report.

### Reports and evidence

| Output | Location |
|

## Configuration

Settings are read in this order; the first one found wins:

1. `-Dkey=value` (JVM system property)
2. Environment variable: upper-case, with dots turned into underscores (`app.ebs.password` → `APP_EBS_PASSWORD`)
3. `src/test/resources/config.local.properties`, or `./config.local.properties` (both git-ignored)
4. `config-<env>.properties`, selected with `-Denv=dev|uat`
5. `config.properties` (committed, no secrets)

| Key | Default | Purpose |
|

## Oracle Forms

### Display rules (mandatory)

- Use the **same display scaling and resolution the anchors were captured at** (100% is preferred; 200% Retina works if the anchors were captured there). Run `scripts/desktop-helper.sh info` to check.
- **macOS Retina screens can't run at 100%.** Anchors captured on a Retina Mac only match on Retina Macs. Use Windows for Forms runs where possible.
- **macOS permissions:** grant **Accessibility** and **Screen Recording** to your terminal or IDE (System Settings → Privacy & Security), then restart it.
- **Anchors are tied to the environment, so the framework supports one anchor set per environment.** Oracle Java 8 `javaws` and OpenWebStart (Java 11) render Forms with different font sizes, and display scale and OS change the pixels too. Anchors are looked up in `images/forms/<app>/<profile>/<module>/<name>.png` first, then in the generic `images/forms/<app>/<module>/<name>.png`. The profile defaults to `<os>-<java8|openwebstart>-<display scale %>` (for example `mac-java8-200`, `windows-java8-100`); `scripts/desktop-helper.sh info` prints it. To add a machine, capture with `desktop-helper crop --name <profile>/login/forms_window_anchor` and the manifest entry is recorded under the same key. If no anchor fits, `forms.anchor.scale.fallback=true` retries with resized copies (`forms.anchor.scales`, minimum similarity `forms.anchor.scale.min.similarity`) and logs which factor matched; capture a proper anchor for that environment to remove the fallback.

  **Adding a new machine or Java runtime (anchor profile):**
  
  1. On that machine run `scripts/desktop-helper.sh info` and note `anchor.profile=` (for example `windows-java8-100`).
  2. Launch Forms the way the tests do and bring the window to the front, not covered by Chrome or the IDE. Screenshots only capture what is on screen.
  3. `scripts/desktop-helper.sh screenshot`, then crop the anchor into the profile folder: `scripts/desktop-helper.sh crop --in <screenshot.png> --region x,y,w,h --name <profile>/login/forms_window_anchor`. The manifest entry is recorded under the same key.
  4. Confirm with `scripts/desktop-helper.sh find src/test/resources/images/forms/<app>/<profile>/login/forms_window_anchor.png` while Forms is visible (expect a high score).
  5. Repeat for the anchors that fail on that machine. The rest keep using the generic set, and the scaled fallback covers small differences until you do.

- **OCR (macOS and elsewhere):** the framework uses the copy of Tesseract bundled with OculiX. If it cannot run, the text comes back empty and steps that read results fail with `No text read from ... (Forms agent and OCR)`.
- **Java 8 updates (macOS):** disable Java 8 auto-updates in System Settings → Java so update alerts don't steal focus during Forms runs.
- **Linux:** use an X11 session; OculiX doesn't support Wayland.

### Forms UI agent (optional, on by default)

Image matching and OCR are sensitive to scaling, themes and fonts. The Forms UI agent reads the Forms client's
real components (windows, field labels and values, buttons, focus) from inside its JVM, so no pixels are involved.

- Source: `src/agent/java` (Java 8 - the Forms client JVM). It is compiled by `./mvnw compile` and packaged into a jar
  at run time by `FormsAgentClient`; nothing extra to install.
- Reading is the main job. It also acts when allowed: `forms.agent.act.type`, `.click` and `.key` send input to the named
  component instead of using the OS keyboard and mouse. It listens on loopback only and requires a random per-session token.
- Requirements: tests run on a **JDK** (not a JRE) as the **same OS user** as the Forms client (on Windows also the
  same elevation level - do not run the tests as administrator against a normal-user Forms window).
- If attach fails while enabled, a WARN is logged and steps behave as described under "Running without the agent" below.
- Page objects use it through `FormsAgentClient.snapshot()` / `FormsSnapshot` (see `PoItemSearchPage.readResultsText`).

### When OCR is used

The agent comes first; OCR is the backup when the agent cannot answer. A recorded click on a named control tries, in
order: the agent, OCR of the text, the recorded picture, the recorded position.

| Use | When OCR runs |
|---------|---------------|
| Recorded click by name | The agent finds no matching control near the recorded position |
| Status bar message | The agent finds no message |
| Item query and Item Search results | The agent is off or returns no text |
| Forms exit and save alerts | The agent is off |
| Error dialog text | After an error image matches, to add detail to the failure message |

OCR uses the Tesseract copy bundled with OculiX, so Tesseract itself does not have to be installed (on macOS the
bundled copy still needs `libpng`, `jpeg-turbo` and `libtiff` from Homebrew).

### Running without the agent

Use this to see how the OculiX, image and OCR paths behave on their own.

**Only stop the agent typing and clicking** (it still finds fields and reads values). OculiX then uses the real keyboard
and mouse, so leave them alone during the run:

```bash
./mvnw verify -Dforms.agent.act.type=false -Dforms.agent.act.click=false -Dforms.agent.act.key=false -Ddebug.decisions=true -Dcucumber.filter.tags="@YourTag"
```

**Turn the agent off completely:**

```bash
./mvnw verify -Dforms.agent.enabled=false -Ddebug.decisions=true -Dcucumber.filter.tags="@YourTag"
```

For the control panel, set the environment variable instead: `FORMS_AGENT_ENABLED=false scripts/test-ui.sh`. To keep the
setting, put `forms.agent.enabled=false` in `config.local.properties`, and remove it afterwards.

With the agent fully off, expect many recorded Forms flows to fail:

- **Fails:** capturing field values, finding fields or buttons by name, and recorded menu, tab and icon clicks.
- **Still works:** key presses, typing into the focused field, and steps that have their own image anchor.

With `debug.decisions=true`, `target/logs/test-run.log` shows which path each step took (search for `DECISION`).

### Checking the OculiX paths

**Recording** needs nothing specific to OculiX. Keep `forms.agent.enabled=true` (it reports the events and the Forms
window position), `record.screenshots=true` and `record.name.clicks=true` (all defaults). A picture is cut out only
for a click that could not be named; the log then says `image anchor saved as ...`.

**Playback:** clicks and keys already go through OculiX by default (`forms.agent.act.click` and `.key` are `false`).
Add `-Dforms.agent.act.type=false` so typing does too, and `-Ddebug.decisions=true` to see what each step used:

| `DECISION` layer | What happened |
|---|---|
| `oculix keys` | OculiX typed |
| `agent` | The agent found the control and OculiX clicked it |
| `ocr` | OculiX clicked text read from the screen |
| `image` | OculiX matched the recorded picture |
| `position (weakest)` | Nothing matched, so the recorded position was clicked |

A passing run does not show that image matching works; only an `image` line does. Turning the agent off does not force
it for recorded clicks, because they then lose the window position.

**Resolution and scaling.** Record and play back with the same display scale, resolution and Forms window size (see
[Display rules](#display-rules-mandatory)).

| Method | Effect of a different display |
|---|---|
| Image | Most sensitive: scale, theme and fonts change the pixels. Recorded pictures are resized by the scale ratio and other sizes are retried, as a fallback only. |
| OCR | Can misread with a different scale or font. |
| Recorded position | Breaks if the Forms window size or layout changes. |
| Agent lookup | Finds the control by name without pixels, so it is affected least. |

### How recorded actions are replayed (by OS)

The framework detects the OS and what is installed at run time and logs one line per run (`Forms replay routes on ...`).
Nothing needs configuring; the settings below only override the detection.

| Recorded action | macOS (applet) | Windows / Linux |
|---|---|---|
| Typing in a named field | Agent focus, then real key events | same |
| Menu command with a known key (View > Query By Example > Enter / Run, File > Save, plus `forms.menu.shortcuts`) | Menu clicks: OCR of the menu text, else the recorded position. Keys are skipped because macOS takes F11 / Ctrl+F11 | The key (F11, Ctrl+F11, Ctrl+S), then OCR, then position |
| Menu command, tab or icon with no known key | OCR of its text, else the recorded position | same |

- OCR, image and position clicks need the Forms window position, which comes from the agent. With
  `forms.agent.enabled=false`, recorded menu, tab and icon clicks are not replayed (a warning says so).
- **Naming at record time:** Forms menus, tabs and icons have no accessible text, so while you record the recorder keeps the
  last few desktop frames in memory, and for each unnamed click reads the text under the pointer from the frame taken
  just before it (the menu is still open there). That text becomes the step's name (`clicks "Edit" at position ...`),
  which is what replay OCR looks for. Frames are never written to disk; nothing is named when OCR reads nothing or the
  text looks like a secret, and that click then replays by position only.
- OCR uses the Tesseract copy bundled with OculiX. An OCR match is accepted only when it is within
  `forms.ocr.max.distance` of the recorded position, so the same word elsewhere on screen is not clicked by mistake.
- A position is stored relative to the main Forms window (never an absolute screen coordinate) and must lie inside it;
  re-record when the window size changes.
- Overrides: `forms.keys.function=true|false` (default `auto`, off on macOS), `forms.ocr.click`, `forms.os`.
- Drafts keep both the key and the click positions in one step, so a draft recorded on a Mac replays correctly on Windows.
- Every click goes through the audit hook, and the log says whether it came from OCR or the position.

### Navigator and menu steps you can write by hand

| Step | What it does |
|---|---|
| `in Forms the user opens "Requisitions > Requisitions" from the Navigator` | Opens a menu entry by name, opening folders on the way |
| `in Forms the user opens the function "<name>"` | Opens a function through the Ctrl+L list, by the name shown there |
| `in Forms the user chooses the menu "Tools > Collapse All"` | Triggers a menu entry by name; fails if it is greyed out |
| `in Forms the user switches the responsibility to "<name>"` | File > Switch Responsibility, checked against the Navigator title |
| `in Forms the user returns to the Navigator` | Closes open forms (F4) without saving |
| `in Forms the user ticks line 2 of "AutoCreate Documents"` | Ticks that line's box (`unticks` clears it); nothing happens if it already is |
| `in Forms the user selects all lines of "AutoCreate Documents"` | Ticks every "Select Line" box on screen; fails if there are no lines or every visible row holds one |

A data file with several groups signs in once: later groups return to the Navigator, switch responsibility if needed and open the menu again. Forms must have been started after the tool was last updated.

## Forms anchors

Oracle Forms draws itself on a Java canvas, so there is no DOM. The framework finds screens by matching small images ("anchors") with OculiX and drives them mainly from the keyboard. The PNGs are captured from your own EBS instance, under `src/test/resources/images/forms/<app>/<module>/`, with metadata in `images/forms/<app>/manifest.properties`.

### Anchors the framework looks for

| File | Required | What to crop |
|------|----------|--------------|
| `login/forms_window_anchor.png` | Yes | Oracle Applications Forms window title bar or logo, top-left of the Forms window |
| `login/navigator_tree_anchor.png` | Yes | "Navigator - <Responsibility>" window header, or the Navigator folder icon |
| `login/find_profile_modal.png` | For System Administrator > Profile > System | "Find System Profile Values" window header |
| `login/status_bar_anchor.png` | Optional | Bottom-left message/status area |
| `security/security_warning_dialog.png` | Optional | Header of the "Do you want to run this application?" or certificate warning dialog |
| `security/security_accept_checkbox.png` | Optional | The "I accept the risk..." checkbox and its label |
| `security/security_run_button.png` | Optional | The "Run" (or "Accept") button |
| `errors/frm_error_dialog.png` | Optional | Header of the Forms "Error" (`FRM-`) dialog |
| `errors/app_error_dialog.png` | Optional | Header of the "Note", "Caution" or "Error" (`APP-`) dialog |

Without the `security/` files the prompts are skipped with a warning, so pre-trust the certificate in OpenWebStart or the Java Control Panel. Without the `errors/` files, error-dialog detection is off.

### Capturing

```bash
scripts/desktop-helper.sh info          # display scale, resolution, anchor.profile
scripts/desktop-helper.sh screenshot    # -> target/agent-screenshots/screen-<ts>.png
scripts/desktop-helper.sh crop --in target/agent-screenshots/screen-<ts>.png \
    --region x,y,w,h --name login/forms_window_anchor
scripts/desktop-helper.sh find src/test/resources/images/forms/ebs/login/forms_window_anchor.png   # expect score >= 0.95
```

### Cropping and matching rules

- Keep crops small and unique, about 20-120 px tall. Include text or an icon edge, never a flat colour area.
- Exclude anything dynamic (dates, user and instance names, record counts, field values). Crop a field's prompt label, not its value.
- Leave the minimise, maximise and close buttons out of window headers. Title bars change colour when inactive, so crop them in the state they will be matched.
- The default similarity is 0.85 (override per image in the manifest). Below 0.75, re-capture instead.
- Never commit full screenshots or crops containing business data.

### When a match fails

1. Open the `before_*` and failure screenshots in the report, and check the target that was outlined.
2. Run `scripts/desktop-helper.sh find <anchor> --similarity 0.7` on the live screen. A score of 0.75-0.85 means rendering drift, so re-capture. No match means the wrong window, the wrong scale, a covered window or a dialog on top.
3. Compare the manifest's `resolution`, `scale` and `os` with `desktop-helper info`.
4. Fix the anchor, not the timeout or the similarity.

### Keyboard first

Use `FormsKey` wherever a keyboard path exists (Ctrl+K in Forms lists your instance's keys): Tab / Shift+Tab (fields), Down / Up (records), Ctrl+S (save), Ctrl+L (list of values), F11 / Ctrl+F11 (enter and execute query; not on macOS, which captures them), F4 (close window), F6 (clear record).

## Adding a new test

1. Agree the business goal, application (`app.id`), responsibility, navigation path, test data and the result that proves success.
2. Write a declarative `.feature` file (`<module>_<capability>.feature`), or record the flow in the control panel and review the draft.
3. For Forms screens, capture the [anchors](#forms-anchors).
4. Add page objects (`pages/forms/...Page extends BaseFormsPage`, `pages/web/...Page extends BaseWebPage`).
5. Add one `stepdefs/<Module>Steps` class that only calls page objects.
6. Run the dry-run, then `@selftest`, then the live run, and review the report and its screenshots.

### Writing Gherkin

- Describe business actions and outcomes, not clicks, keys, images or waits ("the buyer saves the purchase order", not "presses Ctrl+S"). Recorded `@wip` drafts may be mechanical until rewritten.
- One behaviour per scenario. `Then` checks something the business can see, such as a status, number or message.
- No credentials, URLs or instance names. Reuse existing step wording.
- Tags: `@Smoke`, `@Regression`, a module tag (`@PO`, `@SysAdmin`), the application tag (`@EBS`, `@Fusion`), `@selftest` (runs offline), `@wip` (left out of the dry-run).

A new application needs `apps/<id>.properties`, an entry in `apps/apps.txt`, and a login page in `pages/web/<id>/` implementing `AppLoginPage`, registered in `AppPages`.

## Project layout

```
README.md            All project documentation
AGENTS.md            Instructions for coding agents
pom.xml, mvnw(.cmd)  Maven build
project-meta.json    Item creators and dates, used by the control panel

docs/
  demo-image.png                 Picture used in this README
  example-cucumber-html-reports/ Sample report
  examples/                      Sample data files for "With data file" runs
  testcases/                     Business test case documents (Word)

scripts/
  test-ui.(sh|cmd)         Control panel
  desktop-helper.(sh|cmd)  info | screenshot | crop | find | click | type | key
  forms/                   Forms launch helpers (macOS)

src/agent/java/            Forms UI agent (Java 8, runs inside the Forms JVM)
src/main/java/com/centroid/testautomation/
  core/         Shared utilities
    ai/         Optional AI providers (Copilot, Ollama)
    config/     Settings, platform and application profiles
    data/       Data-file runs
    forms/      Forms automation (OculiX, agent client, anchors, launcher)
    learn/      Discovery, learning and failure diagnosis
    record/     Recording, draft generation and replay
    report/     Audit screenshots and HTML report
    run/        Run orchestration and retries
    web/        Playwright browser layer
  pages/        Page objects: web/ and forms/ (per application below them)
  ui/           Control panel server
src/main/resources/        apps/ (profiles), flow/, report/, ui/
src/test/java/             Unit tests, runners/, stepdefs/
src/test/resources/        features/, images/forms/<app>/, mock-oaf/, testdata/, config*.properties

Not in git: target/ (build output and reports), recordings/, .ta-profile/ (learned data), config.local.properties
```

## Troubleshooting

| Symptom | Fix |
|---------|-----|
| `No Java Web Start launcher found` | Install OpenWebStart or set `forms.launcher.path`. The error message lists every location checked. |
| JNLP stays `Unconfirmed *.crdownload` | A Chrome policy is blocking downloads. Ask IT to allow `DownloadRestrictions=0` for the test profile. |
| Forms opens then closes under OpenWebStart (Java 11) | Run `scripts/forms/forms-launcher-router/install.sh`, set the app as the `jnlps` handler (Firefox: Settings > Applications; Chrome: allow it when prompted), add the EBS host to Java's Exception Site List, and keep `forms.launcher.mode=java8` (default) so Forms runs on Oracle Java 8. |
| Forms window never appears | Check `target/logs/forms-launcher.log`. In OpenWebStart Settings, select a Java 8 JVM and trust the EBS certificate. |
| `Visual anchor ... is missing` | Capture it (see [Forms anchors](#forms-anchors)). |
| Anchor found manually but not by the tests | Check scaling and resolution against `manifest.properties`. Re-capture, or lower the anchor's `similarity` slightly (not below 0.75). |
| `Mouse not useable (blocked)` on macOS | Grant Accessibility and Screen Recording, then restart the terminal or IDE. |
| Forms is open and usable by hand, but the test times out with "Oracle Forms window did not appear" | Check in order: (1) `scripts/desktop-helper.sh find <anchor>` succeeds with Forms visible, otherwise re-crop the anchor from the live Java 8 window; (2) Forms is not behind Chrome (macOS 14+ stops background apps taking focus; look for `Activated Forms/Java GUI app(s)` in `target/logs/test-run.log`); (3) Screen Recording and Accessibility are granted to the terminal or IDE running Maven (a System Events `-25211` error means Accessibility is missing). Java 8 launch output is in `~/Library/Logs/FormsJava8/javaws.log`. |
| `No text read from Item Search results (Forms agent and OCR)` | The Forms agent did not attach (or is off) **and** OCR returned nothing. Look for `Bundled Tesseract is unavailable` in `target/logs/test-run.log` (see Prerequisites), or fix the agent: look for `Could not attach the Forms agent` in `target/logs/test-run.log`. |
| `Could not attach the Forms agent to JVM ...` | Run the tests with a **JDK** (not a JRE), as the **same OS user** as the Forms client (on Windows also the same elevation level, not "Run as administrator" against a normal Forms window). Check `forms.agent.vm.patterns` matches the Forms JVM's command line (`jcmd -l` shows it). Until it attaches, steps that find a field, button or position through the agent fail; only steps with their own image anchor or OCR path, and key presses, still work. |
| The agent changed but Forms behaves as before | An already running Forms JVM keeps the old agent class. Restart Forms (each test run starts a fresh one). |
| Change organization loops or picks the wrong function/organization | Limits are `forms.change.org.max.attempts`, `forms.navigator.open.max.attempts` and `forms.lov.reselect.max.attempts` (3 each); the step then fails with a clear message. `forms.navigator.open.method` switches between `double-click` (default) and `click-open`. The wrong-organization check needs the agent. |
| Failure screenshot shows only Chrome, the Forms app is in the Dock | Forms is behind the browser. On macOS 14+ background apps cannot take focus, so raise it by hand when debugging. |
| JVM runs but no window appears and `javaws.log` goes quiet (macOS) | Check `~/Library/Logs/FormsJava8/javaws.log` and `~/Library/Application Support/Oracle/Java/Deployment/log/`, and confirm the Forms launcher router is the default handler for `jnlps` links. |
| Java security prompt blocks the launch | Capture the `images/forms/ebs/security/` anchors, or pre-trust the certificate in OpenWebStart. |

Oracle certifies EBS Forms clients on Oracle's JRE. OpenWebStart is OpenJDK-based and generally works with EBS 12.2. If your support policy requires Oracle JRE 8, set `forms.launcher.path` to its `javaws`.

## Roadmap

Planned work. Nothing here is implemented unless it says so.

### Background agent (main run mode)

The background agent is the **main way to run tests**. The local GUI run (foreground, loopback only, one job at a time through `JobManager`) stays as the developer and recording mode. Findings from review: the web tier is now Playwright (`core/web/DriverManager`, `browser.headless`, default `false`), so OAF can already run headless; Forms (OculiX) needs a real, logged-in desktop session and cannot run headless. `JobManager` has `Kind { NONE, RUN, PROBE, RECORD }` and allows one job at a time; `UiServer` binds to loopback only with a session token.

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
7. Add the Forms (OculiX) variant for a screen with no API. It runs serially, depends on image anchors, and needs a dedicated desktop.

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

## Design notes: Flows

Status: draft for review. No code written yet.

#### Goal
Build one end-to-end test from pieces (step ranges) of several recordings, and run and deploy it like a single recording.

#### Non-goals (first version)
- Editing the built flow by hand (edit the source recording or `flow.json`, then rebuild).
- Flow-level loops and CSV data (later slices).
- Replacing "starts after" (it stays for setup chains).
- Background agent, data loader, step probe (see the other items above).

#### Scenarios (to confirm with real recordings)
1. Create PO (recording A, steps 1-30) -> Approve PO (B, steps 5-20) -> Receive (C). The PO number is captured in A and used in B.
2. Same flow, run for several PO data sets.
3. A segment that repeats a block of lines inside one session.

#### Data model
- `flows/<name>/flow.json`: ordered segments `{recording, from, to}`. References only, no copied steps.
- Build output: a normal `recordings/<name>/` plus the generated feature and page classes. Derived, never hand-edited, marked stale when a source changes.
- A flow is an item inside the project. It is not a project.

#### Merge rules
- Keep only the first LOGIN and the first OPEN_FORMS.
- Check that the last window of one segment matches the first window of the next. Warn, do not guess.
- Prefix duplicate parameter names with the segment name.
- Secrets stay in configuration.
- CAPTURE: names persist across segments. The build fails if a used name was not captured earlier. Conflicting captures are flagged.
- LOGIC steps travel with their source segment.

#### Parameters and loops (later slices)
- Flow-level parameter set, with optional linking across segments.
- Loops are defined on a step range in `flow.json`. SESSION mode loops a self-contained block. OUTLINE mode loops the whole flow. A loop that includes login or Forms launch is refused.
- Reuse `Parameterizer`.

#### Biggest risk
Cutting a Forms recording at an arbitrary step: the screen state at the cut may not match what the next segment expects.
Spike first: merge two real recordings by script, replay once, record the result.

#### Slices
0. Spike: merge two real segments and replay (no UI).
1. Recording-to-feature link (see below).
2. `FlowBuilder` with unit tests (merge, connection checks, capture checks).
3. `flows/` store and `flow/*` routes in `UiServer`.
4. Flows section in `index.html`.
5. Flow parameters.
6. Flow loops.

#### Recording-to-feature link (slice 1)
Today promote copies a recording into `src/test/resources/features/` and the only tie is the `@flow:<slug>` tag. Nothing stored says which feature came from which recording, so they drift apart when either changes.
- At promote time, record `{recording, feature, scenario, recording revision}` in `project-meta.json` (or a file next to it). For an appended scenario the link is recording to scenario, not to the whole file.
- Uses: stale warning when a recording is re-recorded or edited after promote; run result per recording; warning before rename or delete; the same link a flow needs for its built feature and its reverse "used by" list.
- Placed after the spike so it is not built if flows change shape.
- To check first: how the `@flow:<slug>` tag behaves when a recording is appended to an existing feature.

#### Revisions and standalone export (decided)
- "Export flow as standalone" is in scope. The export holds the built recording, feature, page classes and a copy of the source segments, so it runs with no link to the project's other recordings.
- Revisions follow the same workflow the project uses today for features (`Revisions`) and recordings (`Rerecord` backups):
  1. Start a revision: copy `flows/<name>/flow.json` to a working copy under `recordings/revisions/` (derived, git-ignored). The live flow is untouched.
  2. Edit the working copy (add, remove or reorder segments, change ranges) and build it to try it.
  3. Promote: write it as the next version (`<name>_v2`) without overwriting anything. The previous version can be retired to `.ta-profile/trash/` so both do not run twice.
  4. Restore: take any earlier version back from its backup, as `record/restore` does for recordings.
- Each build records which `flow.json` version it came from.
- Hand edits to the built recording are not allowed. To edit it by hand, use "Detach": the flow becomes a plain recording (no recipe, no stale marking) and the normal recording revisions apply.

#### Links from a flow
- **To recordings:** each segment links to its source recording and step range (opens the recording at that step). A missing or changed source shows as stale.
- **From recordings (reverse):** a recording lists the flows that use it, so changing or deleting it warns which flows are affected.
- **To the project:** the flow is listed in the project's items and `project-meta.json` (creator, dates), and is included in project export.
- **To runs:** "Run flow" starts the normal run job for the built feature. The flow keeps its last run result and links to the report (through the `@flow:<slug>` tag the feature already carries). Run history per flow version shows which version passed.
- **To the built output:** links to the generated feature and page classes.

#### Diagram editor and control flow (decided direction)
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

#### Scenarios, exceptions and suggestions (decided direction)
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

#### Robustness (decided direction)
No design removes all later work. The aim is to fix now what is costly to change later, and keep the rest additive.

##### Decide first (costly to retrofit)
1. **Versioned `flow.json` with migrations.** A `version` field, plus one small migrator per version bump. Old flows and exports must open after a format change.
2. **Stable node IDs.** Every node has an ID that never changes on reorder or edit. Run history, suggestions, links, and report sub-steps use the ID, not a line number.
3. **Typed variable scope.** Scopes: flow, loop iteration, segment. Types: text, number, date, boolean. Types make conditions such as `PO total > 1000` safe.
4. **One small expression language** for conditions and `set`, built on the existing `Expressions` class. No arbitrary Java.
5. **Secrets by reference only.** The flow file, export, report and screenshots never hold a secret value. Captured values and screenshots need an explicit mask rule.
6. **Idempotency and cleanup contract.** A segment declares what it creates (for example a PO). The framework warns when a retry or re-run could create a duplicate, and `finally` knows what to clean up.

##### Build into the first usable slices
7. **Validation before run ("Check flow").** Finds missing captures, unknown variables, a loop without a cap, a loop around login, and segments whose screens do not connect. Runs on save and before every run.
8. **Run records.** Per run: flow version, data row, node path taken, captured values (masked), and diagnosis. This makes failures reproducible and trends visible.
9. **Resume.** After a failure in a data-driven flow, resume from the failed row, or retry only the failed rows.
10. **Timeouts at every level:** node, flow, and data row. A hung Forms screen must not hold the single job slot.
11. **Dry run.** Walk the tree without touching the application, to show which branches and iterations would execute for given data.
12. **Flaky tracking.** Count pass and fail per node over time. A node that passes only on retry is flagged, not hidden.

##### Safe to add later (no rework if 1-6 are done)
- Sub-flows: a reusable flow called from another with parameters.
- Parallel branches (likely OAF only, since Forms needs one desktop per job).
- Scheduling and CI submission (the parked background agent item).
- Diff view between flow versions.
- Import and export between projects, and a flow template library.
- Permissions and an audit log of who changed a flow (only if several people share a project).

##### Process safeguards
- **Contract tests:** a small fixed set of flows (linear, if, loop, try/catch) run against `mock-oaf` on every build, so the interpreter stays correct as node types are added.
- **Golden-file tests:** a given `flow.json` always builds the same output, so a refactor shows as a diff.
- **Spike results** are written into this note, so the design rests on measurements.

##### Deliberately excluded
A free-form goto, user-written scripting inside nodes, and a separately stored visual layout. Each weakens the lossless diagram-to-file round trip, which the design depends on.

#### Decisions (confirmed)
- **Runtime:** the interpreter (flow runner) is the model for flows with control flow. Segment-only flows may still compile to a flat feature.
- **Errors:** `catch` can handle every kind of error. `retry` applies by default to element not found, timeout and application error message. Assertion failures can be caught but are not retried by default.
- **Suggestions:** an accepted suggestion always applies to a revision of the flow, never straight to the live flow.
- **Stale flows:** rebuild only on request.

#### Slices (updated, replaces the list above)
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

#### Open questions
- Which real recordings to use for the spike? (Needed before slice 0.)

## History

- **Web tier:** moved from Selenium to Playwright, because auto-waiting removes most hand-written wait and download workarounds, and frames and shadow DOM suit OAF and Fusion pages. The Appium mobile tier was removed with Selenium.
- **Forms tier:** moved from SikuliX to OculiX, the maintained fork, which runs natively on Apple Silicon.
- Earlier documents (agent rules, skills, the Selenium/Playwright evaluation) are in git history.
