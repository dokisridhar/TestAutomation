# Project Overview and Running Guide

## What this project does

This project is a Java 17 test automation framework for Oracle E-Business Suite (EBS) and similar applications. It lets test scenarios describe business flows in Cucumber/Gherkin and then exercises the application's web and desktop interfaces.

The framework currently includes:

- **OAF web automation:** Selenium drives the EBS login page, Home Page, responsibilities, and menu navigation.
- **Oracle Forms automation:** SikuliX locates Forms windows and controls using captured image anchors; keyboard shortcuts are preferred where possible.
- **Android automation scaffolding:** Appium 2 support is available for native or hybrid Android applications when configured.
- **Evidence and reports:** Screenshots are captured before UI actions, and a Cucumber-based HTML report is generated with scenario results and evidence.
- **Offline self-test:** A local mock OAF page exercises the web flow, JNLP download handling, audit screenshots, and report generation without an EBS server.

## How a test runs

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
Selenium/OAF       SikuliX/Forms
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
2. `RunCucumberTest` selects scenarios by tag (the default is `@Smoke`).
3. Step definitions bind each Gherkin phrase to a Java method and delegate UI work to page objects.
4. Selenium handles browser screens. When a scenario opens an Oracle Forms function, the browser requests a JNLP file and the framework can launch it with OpenWebStart or a Java 8 Web Start launcher.
5. Forms page objects use SikuliX image matching, bounded to the Forms window, and OCR where results need to be read.
6. Cucumber results, logs, screenshots, and an HTML report are written under `target/`.

For example, [po_item_search.feature](src/test/resources/features/po_item_search.feature) logs in, opens the Purchasing Item Search form, selects an organization, and checks that expected item identifiers appear in the results.

## What you need to run it

### Offline checks and self-test

For compilation, step-definition validation, and the offline `@selftest`, you need:

- JDK 17 or newer.
- A terminal and the repository's Maven wrapper (`./mvnw`; no separate Maven install is required).
- Chrome or Edge for the browser self-test. Use headless mode in CI or on machines without a desktop.
- Network access on the first run so Maven can download dependencies.

The `@selftest` uses the project's local mock page. It does **not** need EBS credentials, OpenWebStart, or Oracle Forms.

### Live EBS web and Forms tests

In addition to the above, live tests need:

- Network access to an EBS environment and valid test credentials with the required responsibilities and functions.
- Chrome or Edge.
- OpenWebStart, or Oracle JRE 8 `javaws`, to launch Oracle Forms (Java 17 no longer includes Java Web Start).
- An interactive, unlocked desktop for Forms automation. SikuliX cannot operate in a headless session.
- The image anchors for the Forms screens used by the scenarios, under `src/test/resources/images/forms/`.

Forms runs require display scaling at **100%** and the resolution used when the anchors were captured. On macOS, grant the terminal or IDE Accessibility and Screen Recording permissions. Apple Silicon Macs also need an x86_64 JDK 17 under Rosetta for the Forms/SikuliX native libraries; otherwise run Forms tests on a supported Windows desktop. The web-only portions and offline self-test can run without this Forms desktop setup.

#### Apple Silicon Mac setup for Forms tests

SikuliX 2.0.5 ships Intel-only OpenCV libraries, so image matching fails on an arm64 JVM. Run Maven with an **x86_64 JDK 17** under Rosetta:

1. Install Temurin 17 for macOS **x64** (the `.tar.gz` from adoptium.net, extracted into `~/Library/Java/JavaVirtualMachines/`, needs no sudo).
2. Confirm it is found: `/usr/libexec/java_home -v 17 -a x86_64` must print the x64 JDK, not an arm64 one.
3. In every terminal that runs Forms tests: `export JAVA_HOME=$(/usr/libexec/java_home -v 17 -a x86_64)`.
4. Check with `scripts/desktop-helper.sh info`. The "Intel-only OpenCV" warning must be gone.

Also grant the terminal or IDE that runs Maven **Accessibility** and **Screen & System Audio Recording** permission (System Settings, Privacy & Security), then fully restart it.

#### Forms launcher mode and anchors

- `forms.launcher.mode=java8` (the default) opens Forms through Oracle Java 8 `javaws` via the "Forms Launcher Router" app (`scripts/forms/forms-launcher-router/install.sh`). Launch output goes to `~/Library/Logs/FormsJava8/javaws.log`.
- Anchors are matched per **environment profile**: `images/forms/<profile>/<module>/<name>.png` wins over the generic `images/forms/<module>/<name>.png`. The profile defaults to `<os>-<java8|openwebstart>-<display scale %>` (this Mac: `mac-java8-200`; check with `scripts/desktop-helper.sh info`). Java 8 and OpenWebStart render Forms with different font sizes, so each combination needs its own capture. To support another machine, capture on it into its own profile folder:

  ```bash
  scripts/desktop-helper.sh screenshot
  scripts/desktop-helper.sh crop --in <screenshot.png> --region x,y,w,h --name <profile>/login/forms_window_anchor
  scripts/desktop-helper.sh find src/test/resources/images/forms/<profile>/login/forms_window_anchor.png
  ```

  **Adding a new machine or Java runtime (anchor profile):**
  
  1. On that machine run `scripts/desktop-helper.sh info` and note `anchor.profile=` (for example `windows-java8-100`). Check there is no "Intel-only OpenCV" warning (Apple Silicon needs the x86_64 JDK 17).
  2. Launch Forms the way the tests do and bring the window to the front, not covered by Chrome or the IDE. Screenshots only capture what is on screen.
  3. `scripts/desktop-helper.sh screenshot`, then crop the anchor into the profile folder: `scripts/desktop-helper.sh crop --in <screenshot.png> --region x,y,w,h --name <profile>/login/forms_window_anchor`. The manifest entry is recorded under the same key.
  4. Confirm with `scripts/desktop-helper.sh find src/test/resources/images/forms/<profile>/login/forms_window_anchor.png` while Forms is visible (expect a high score).
  5. Repeat for the anchors that fail on that machine. The rest keep using the generic set, and the scaled fallback covers small differences until you do.

  If no anchor fits, a scaled-match fallback (`forms.anchor.scale.fallback`, `forms.anchor.scales`) retries with resized copies and logs the factor that matched. Treat that log line as a prompt to capture a proper anchor for the environment.

  The remaining Forms anchors (for example the Navigator and Find Profile windows) may need the same re-capture.
- The Forms window must be visible on the active display and Space, not covered by Chrome. SikuliX only sees what is on screen.

Android scenarios additionally require an Android emulator or device, Appium 2 with UiAutomator2, and the app settings described in [README.md](README.md#configuration).

## Configure a live EBS environment

Do not commit credentials. Use environment variables or the git-ignored `config.local.properties` file:

```bash
cp src/test/resources/config.local.properties.example src/test/resources/config.local.properties
```

Edit the local copy with the EBS base URL and a dedicated test account. Alternatively, set `EBS_BASE_URL`, `EBS_USERNAME`, and `EBS_PASSWORD` in your shell or CI secret store. The framework also supports environment-specific configuration such as `-Denv=uat`; see [README.md](README.md#configuration) for precedence and available settings.

## Common commands

Run these from the repository root.

```bash
# Compile production and test code
./mvnw clean test-compile

# Check that all non-WIP Gherkin steps have matching step definitions (no EBS required)
./mvnw test -Dcucumber.execution.dry-run=true \
  -Dmaven.test.failure.ignore=false \
  -Dcucumber.filter.tags="not @wip"

# Run the offline web/framework self-test (no EBS or Forms launcher required)
./mvnw verify -Dcucumber.filter.tags=@selftest -Dbrowser.headless=true

# Run the default @Smoke suite against the configured live EBS environment
./mvnw verify

# Run a selected set of tagged Cucumber scenarios
./mvnw verify -Dtest=RunCucumberTest \
  -Dcucumber.filter.tags="@Smoke and not @wip"

# Run JUnit unit tests without the Cucumber runner
./mvnw test -Dtest="*Test,!RunCucumberTest" \
  -Dmaven.test.failure.ignore=false
```

On Windows, use `mvnw.cmd` instead of `./mvnw`.

> **Before running `./mvnw verify` without the `@selftest` filter:** it uses the default `@Smoke` tag and attempts a live EBS test. Configure the EBS URL and credentials first, and make sure the required browser and, for Forms scenarios, desktop launcher and anchors are available.

## How recorded Forms menus and tabs are replayed

Menu commands, tabs and icons in Oracle Forms have no accessible name, so replay depends on the machine. On macOS the
framework clicks the menu text found by OCR (tesseract), and uses the recorded position inside the Forms window if OCR
finds nothing near it. On Windows it presses the shortcut key (F11, Ctrl+F11, Ctrl+S) first, then OCR, then position.
Typing into fields always goes through the Forms agent. The log shows which route each click used. Details: README,
"How recorded Forms actions are replayed (by OS)".

These clicks have no name when the agent reports them, so the recorder names them while you record: it keeps the last
few desktop frames in memory, and for each unnamed click reads the text under the pointer (OCR) from the frame taken just
before it, when the menu is still open. That text is what replay searches for. Nothing is written to disk, and a click
whose text cannot be read (or looks like a secret) stays unnamed and replays by position. Hold the pointer on a menu item
for about half a second before clicking. Switches: `record.name.clicks`, `record.frame.ms`. Old recordings are not
renamed; re-record them.

## Where to find results

- **Interactive report:** `target/cucumber-html-reports/index.html`
- **Cucumber HTML, JSON, and JUnit XML:** `target/cucumber-reports/`
- **Pre-action audit screenshots:** `target/audit-screenshots/<run>/<scenario>/`
- **Failure screenshots:** `target/failure-screenshots/`
- **Logs:** `target/logs/`, including Forms launcher output

## Troubleshooting: "Oracle Forms window did not appear within 45s"

The Forms applet can be open and usable by hand while the automation still times out. Check these in order:

| Symptom | Cause and fix |
|---------|---------------|
| `desktop-helper info` prints "Intel-only OpenCV" | arm64 JVM. Use the x86_64 JDK 17 (see Apple Silicon setup above). |
| `find` returns `found=false` with Forms visible in the screenshot | The anchor does not match this Java runtime or display. Re-crop it from a fresh screenshot of the live window. |
| Failure screenshot shows only Chrome, Forms app is in the Dock | Forms is behind the browser. On macOS 14+ background apps cannot take focus, so raise it by hand when debugging. Look for `Activated Forms/Java GUI app(s)` in `target/logs/test-run.log` to confirm the Forms app registered. |
| Screenshots miss other apps' windows, or typing and clicks do nothing | Missing Screen Recording or Accessibility permission for the terminal or IDE. A System Events `-25211` error means Accessibility is missing. |
| JVM runs but no window appears and `javaws.log` goes quiet | Check `~/Library/Logs/FormsJava8/javaws.log` and `~/Library/Application Support/Oracle/Java/Deployment/log/`. Confirm the Forms launcher router is the default handler for `jnlps` links. |

See [README.md](README.md) for full configuration options, platform-specific setup, troubleshooting, and instructions for adding a test.
