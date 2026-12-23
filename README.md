# Oracle EBS Hybrid Test Automation Starter

A starter test automation framework for **Oracle E-Business Suite or other Applications**. Assists in building automated tests using AI Agents, running those tests, and then generates a report (like the one below) showing all tests ran successfully. Meant for Oracle E-Business Suite, but could be used for anything. It is capable of working with webpages AND desktop applications, unlike most other off-the-shelf frameworks. 

![demo-pic](docs/demo-image.png)

[View Sample Report](docs/example-cucumber-html-reports/index.html)

For a concise explanation of the architecture, prerequisites, setup, and common run commands, see [docs/PROJECT_OVERVIEW.md](docs/PROJECT_OVERVIEW.md).

## Key components

```mermaid
flowchart LR
  Feat["Gherkin Features\n(*.feature)"] --> Runner["Cucumber + JUnit 5\n(RunCucumberTest)"]
  Runner --> Steps["Step Definitions\n(LoginSteps / SelfTestSteps)"]
  Steps --> Web["OAF Web Tier\n(Playwright Page Objects)"]
  Steps --> Forms["Oracle Forms Tier\n(SikuliX + Keyboard)"]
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
| **Oracle Forms Tier (SikuliX)** | [`pages/forms/`](src/main/java/com/centroid/testautomation/pages/forms/) · [`SikuliManager.java`](src/main/java/com/centroid/testautomation/core/forms/SikuliManager.java) · [`BaseFormsPage.java`](src/main/java/com/centroid/testautomation/core/forms/BaseFormsPage.java) | Automates the thick-client Java Forms canvas using region-bounded visual anchor matching, keyboard-first `FormsKey` shortcuts, Java security prompt handling, and `FRM-`/`APP-` error detection. |
| **Forms Visual Anchors** | [`src/test/resources/images/forms/`](src/test/resources/images/forms/) | Cropped PNG reference images and `manifest.properties` (similarity thresholds, capture resolution, and 100% display scale metadata) used by SikuliX to locate Forms windows and fields. |
| **Audit Screenshots** *(generated on run)* | [`AuditScreenshotManager.java`](src/main/java/com/centroid/testautomation/core/report/AuditScreenshotManager.java) · [`target/audit-screenshots/`](target/audit-screenshots/) | Captures a PNG before every click/keystroke (outlining web targets in red, skipping secrets) and on failures so reviewers can audit every action. |
| **HTML Report** *(generated after `./mvnw verify`)* | [`ModernHtmlReportGenerator.java`](src/main/java/com/centroid/testautomation/core/report/ModernHtmlReportGenerator.java) · [`target/cucumber-html-reports/index.html`](target/cucumber-html-reports/index.html) | Builds a portable, zippable Tailwind + DaisyUI report (`index.html` + `images/*.png`) with theme switching, Business view, and a keyboard-navigable screenshot walkthrough. |
| **Configuration** | [`config.properties`](src/test/resources/config.properties) · [`config.local.properties.example`](src/test/resources/config.local.properties.example) | Layered settings (JVM `-D` props → env vars → git-ignored `config.local.properties` → `config-<env>.properties` → defaults) with automatic password masking. |
| **Agent Guide & Skills** | [`AGENTS.md`](AGENTS.md) · [`.agent/skills/`](.agent/skills/) · [`scripts/desktop-helper.sh`](scripts/desktop-helper.sh) | Governance rules, coding-agent workflows (screenshot intake, BDD authoring, self-verification), and a Java `Robot`/SikuliX CLI for desktop inspection and cropping. |

It covers both EBS tiers:

| Tier | Technology | How it is automated |
|------|-----------|---------------------|
| OAF (HTML) – login, Home Page, responsibilities | Playwright for Java 1.66 (installed Chrome/Edge) | Page Objects in `pages/web/` |
| Oracle Forms (Java Web Start / JNLP) | SikuliX 2.0.5 + keyboard shortcuts | Page Objects in `pages/forms/`, visual anchors in `images/forms/<app>/` |
| Scenarios | Cucumber 8.1 BDD (JUnit 5.14) | Declarative `.feature` files |

Other features:
- **Audit trail.** A screenshot is taken before every click and keystroke. The clicked element is outlined in red. Screenshots are saved to disk and embedded in the HTML report.
- **HTML report.** `ModernHtmlReportGenerator` builds a dark-theme interactive report on `./mvnw verify` with step-by-step screenshot walkthroughs. A built-in Cucumber HTML report is also produced.
- **Coding-agent support.** `AGENTS.md`, three skills in `.agent/skills/`, a desktop helper tool (screenshot, crop, find, click, type, key), and an offline OAF mock for self-testing.

---

## Prerequisites

| Need | Why | Recommended |
|------|-----|-------------|
| **JDK 17+** (OpenJDK) | Runs the tests. The Maven build fails on older versions. | [Eclipse Temurin 17](https://adoptium.net) |
| **Forms client launcher** | Java 17 has no `javaws`; the Forms client runs in its **own** JVM | [OpenWebStart](https://openwebstart.com) (OpenJDK-based). Oracle JRE 8 `javaws` works as a fallback. |
| **A JDK, not a JRE** (JDK 17 above) | The optional Forms UI agent attaches to the Forms JVM through the JDK Attach API (module `jdk.attach`) | Already covered by JDK 17 |
| **Tesseract OCR** (`tesseract` on the `PATH`) | Reads on-screen text when the Forms UI agent is off or cannot attach (for example the Item Search results). **Not needed while `forms.agent.enabled=true` and the agent attaches.** | macOS: `brew install tesseract`. Windows: installer from the [UB Mannheim builds](https://github.com/UB-Mannheim/tesseract/wiki); add it to the `PATH`. Linux: `apt install tesseract-ocr`. |
| Chrome or Edge | OAF tier | Latest stable |
| An interactive desktop session | SikuliX needs a real, unlocked screen | Windows is recommended for Forms runs |

You don't need to install Maven; `./mvnw` downloads it.

### Dependency versions

Versions are set in [`pom.xml`](pom.xml); this table is a reference (last reviewed 2026-12-18, checked against Maven Central). Update both together.

| Library | Version | Notes |
|---------|---------|-------|
| Playwright for Java | 1.66.1 | Latest stable |
| SikuliX (`sikulixapi`) | 2.0.5 | Final release; Intel-only OpenCV (see the Apple Silicon note below) |
| Cucumber (java, junit-platform-engine, picocontainer) | 8.1.0 | Latest stable |
| JUnit 5 (BOM) | 5.14.4 | JUnit 6 is milestone only |
| SLF4J / log4j-over-slf4j | 2.0.20 | 2.1 is alpha only |
| Logback | 1.6.10 | Latest stable |
| Jackson databind (`tools.jackson.core`, test scope) | 3.3.1 | Cucumber JSON report |
| Netty BOM (override) | 4.2.22.Final | Security override for transitive Netty |
| commons-compress / commons-io / commons-beanutils / xmlgraphics-commons | 1.28.0 / 2.22.0 / 1.11.0 / 2.12 | Security overrides for SikuliX transitives |
| commons-collections | 3.2.2 | Last release of this artifact |
| PDFBox / FontBox | 2.0.37 | Pinned on 2.x; 3.x is a major API change |
| maven-enforcer / compiler / surefire / dependency / exec plugins | 3.7.0 / 3.16.0 / 3.7.0 / 3.11.0 / 3.8.0 | Compiler plugin 4.0 is beta only |

### The two-JVM model

```
 ┌───────────── Test JVM (OpenJDK 17) ─────────────┐        ┌──── Forms JVM (OpenWebStart / JRE 8) ────┐
 │ Cucumber → Page Objects → Playwright ─► Browser  │ .jnlp  │  Oracle Forms applet (frmall.jar)        │
 │                         → SikuliX  ──► Screen ◄─┼────────┤  drawn on the desktop                    │
 └─────────────────────────────────────────────────┘        └──────────────────────────────────────────┘
```

SikuliX only reads pixels and sends keystrokes, so the Forms JVM's version doesn't matter to the tests.

With `forms.agent.enabled=true` (default) a small read-only agent is also attached to the Forms JVM, so page objects can read real field values and window titles instead of OCR (see [Forms UI agent](#forms-ui-agent-optional-on-by-default)). Keystrokes and clicks still go through SikuliX.

### Display rules for Forms (mandatory)
- Use the **same display scaling and resolution the anchors were captured at** (100% is preferred; 200% Retina works if the anchors were captured there). On Apple Silicon, Forms replay needs an x86_64 JDK 17 (`scripts/test-ui.sh` selects it). Run `scripts/desktop-helper.sh info` to check.
- **macOS Retina screens can't run at 100%.** Anchors captured on a Retina Mac only match on Retina Macs. Use Windows for Forms runs where possible.
- **macOS permissions:** grant **Accessibility** and **Screen Recording** to your terminal or IDE (System Settings → Privacy & Security), then restart it.
- **Apple Silicon Macs:** SikuliX 2.0.5 ships Intel-only OpenCV libraries, so image matching fails on an arm64 JVM. Use an x86_64 JDK 17 under Rosetta (`export JAVA_HOME=$(/usr/libexec/java_home -v 17 -a x86_64)`), or run Forms tests on Windows. The web tier and `@selftest` work on any architecture. To install one without sudo, download the Temurin 17 **macOS x64** `.tar.gz` (adoptium.net), extract it into `~/Library/Java/JavaVirtualMachines/`, and confirm `/usr/libexec/java_home -v 17 -a x86_64` prints it (not an arm64 JDK). Set `JAVA_HOME` in every terminal that runs Forms tests, and check that `scripts/desktop-helper.sh info` no longer prints the OpenCV warning.
- **Anchors are tied to the environment, so the framework supports one anchor set per environment.** Oracle Java 8 `javaws` and OpenWebStart (Java 11) render Forms with different font sizes, and display scale and OS change the pixels too. Anchors are looked up in `images/forms/<app>/<profile>/<module>/<name>.png` first, then in the generic `images/forms/<app>/<module>/<name>.png`. The profile defaults to `<os>-<java8|openwebstart>-<display scale %>` (for example `mac-java8-200`, `windows-java8-100`); `scripts/desktop-helper.sh info` prints it. To add a machine, capture with `desktop-helper crop --name <profile>/login/forms_window_anchor` and the manifest entry is recorded under the same key. If no anchor fits, `forms.anchor.scale.fallback=true` retries with resized copies (`forms.anchor.scales`, minimum similarity `forms.anchor.scale.min.similarity`) and logs which factor matched; capture a proper anchor for that environment to remove the fallback.

  **Adding a new machine or Java runtime (anchor profile):**
  
  1. On that machine run `scripts/desktop-helper.sh info` and note `anchor.profile=` (for example `windows-java8-100`). Check there is no "Intel-only OpenCV" warning (Apple Silicon needs the x86_64 JDK 17).
  2. Launch Forms the way the tests do and bring the window to the front, not covered by Chrome or the IDE. Screenshots only capture what is on screen.
  3. `scripts/desktop-helper.sh screenshot`, then crop the anchor into the profile folder: `scripts/desktop-helper.sh crop --in <screenshot.png> --region x,y,w,h --name <profile>/login/forms_window_anchor`. The manifest entry is recorded under the same key.
  4. Confirm with `scripts/desktop-helper.sh find src/test/resources/images/forms/<app>/<profile>/login/forms_window_anchor.png` while Forms is visible (expect a high score).
  5. Repeat for the anchors that fail on that machine. The rest keep using the generic set, and the scaled fallback covers small differences until you do.

- **OCR (macOS and elsewhere):** OCR is only used when the Forms UI agent is off or cannot attach. `SikuliManager.readText` runs the `tesseract` command-line tool first (`brew install tesseract` on macOS); SikuliX's bundled Tess4J 4.5.4 is the fallback, but it is incompatible with Homebrew Tesseract 5 and needs `libtesseract.dylib`, which is usually missing. With neither available the text comes back empty and steps that read results fail with `No text read from ... (Forms agent and OCR)`. Check with `which tesseract`.
- **Java 8 updates (macOS):** disable Java 8 auto-updates in System Settings → Java so update alerts don't steal focus during Forms runs.
- **Linux:** use an X11 session; SikuliX doesn't support Wayland.

---

## Quick start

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

### Reports and evidence

| Output | Location |
|--------|----------|
| **HTML report** (open this one) | `target/cucumber-html-reports/index.html` + `report.css` + `images/*.png` (100% offline, zippable bundle with theme selector, Business view & screenshot walkthrough) |
| Cucumber HTML / JSON / JUnit XML | `target/cucumber-reports/` |
| Audit screenshots (one before each action) | `target/audit-screenshots/<run>/<scenario>/NNN_before_click_<what>.png` |
| Failure screenshots (browser + desktop) | Embedded in the report, plus `target/failure-screenshots/` |
| Logs | `target/logs/test-run.log` and `target/logs/scenarios/<scenario>.log` |
| Forms launcher output | `target/logs/forms-launcher.log` |
| Forms launcher diagnostics | When the Forms window does not appear, the run log lists Forms/Java processes and the last 25 lines of `forms.launcher.log` (default `target/logs/forms-launcher.log`) and `forms.javaws.log` (default `~/Library/Logs/FormsJava8/javaws.log`) |
| GUI server log | `.ta-profile/ui.log` (rolling, git-ignored); records why the GUI exited |

`./mvnw verify` always generates the report, then fails the build if any scenario failed.

---

## Configuration

Settings are read in this order; the first one found wins:

1. `-Dkey=value` (JVM system property)
2. Environment variable: upper-case, with dots turned into underscores (`app.ebs.password` → `APP_EBS_PASSWORD`)
3. `src/test/resources/config.local.properties`, or `./config.local.properties` (both git-ignored)
4. `config-<env>.properties`, selected with `-Denv=dev|uat`
5. `config.properties` (committed, no secrets)

| Key | Default | Purpose |
|-----|---------|---------|
| `fusion.login.path`, `fusion.home.url.contains`, `fusion.login.error.selector`, `fusion.logout.path` | sign-in redirect path, `/faces/`, alert/message selector, `/fscmUI/adfAuthentication?logout=true` | Fusion web settings. The sign-in locators were read from the real identity-cloud page; the home check, error text and logout path are not yet verified against a signed-in session. |
| `app.id` | `ebs` | Application under test; selects `src/main/resources/apps/<id>.properties` (list ids in `apps/apps.txt`). Also the GUI header selector. |
| `app.<id>.base.url`, `app.<id>.username`, `app.<id>.password` | demo URL for `ebs`, *(none)*, *(none)* | Connection per application (env: `APP_<ID>_BASE_URL` …). Set user name and password in the GUI Settings tab. Legacy `ebs.*` / `EBS_*` keys still work for `ebs` only, never for another application. |
| `oaf.login.path` | `/OA_HTML/AppsLogin` | Login page path |
| `oaf.login.username.selector`, `oaf.login.password.selector`, `oaf.login.submit.selector` | `#usernameField`, `#passwordField`, `#SubmitButton, ...` | Override CSS selectors for SSO/OAM or customized login pages |
| `browser` / `browser.headless` | `chrome` / `false` | `chrome` or `edge` |
| `forms.anchor.profile` | `auto` | Anchor set folder: `auto` (`<os>-<java8\|openwebstart>-<scale %>`), `none`, or a fixed name |
| `forms.anchor.scale.fallback` | `true` | Retry an unmatched anchor with resized copies |
| `forms.keys.function` | `auto` | `true`/`false`/`auto`: whether recorded menu commands are replayed as function keys (F11, Ctrl+F11). `auto` is off on macOS, where the system captures them, so the recorded menu clicks are replayed by position |
| `forms.ocr.click` | `true` | Click recorded menus, tabs and icons by the text they show (Tesseract OCR inside the Forms window, nearest to the recorded position) before falling back to the recorded position. Needs `tesseract` on the PATH |
| `forms.ocr.max.distance` | `250` | Furthest an OCR match may be from the recorded position (screen points) to be accepted |
| `record.name.clicks` | `true` | While recording, name Forms menu/tab/icon clicks by reading the screen text under the pointer (needs Tesseract) |
| `record.frame.ms` | `350` | How often the recorder keeps a desktop frame for that naming (kept in memory only, last 4) |
| `record.debug.ocr` | `false` | When OCR cannot name a Forms click, save the cropped desktop region (red cross = mapped click point) to `recordings/<name>/shots/ocr-debug/` and log the window bounds. Off by default because the crop contains desktop pixels |
| `forms.menu.shortcuts` | _(empty)_ | Extra recorded menu paths replaced by a key in generated drafts, e.g. `Edit>Clear>Record=Shift+F6;File>Save=Ctrl+S` (built in: the standard Query By Example, Save, New, Delete, Duplicate and Clear menu commands). A value may be a key or a function name |
| `forms.key.<function>` | Oracle default | Key for each Forms function, e.g. `forms.key.insert_record=Ctrl+Down`, editable in Settings per application. Steps may use the function name or the words in `forms.key.words`; converted recordings use the function name. "Discover client" compares them with the instance's Show Keys list, and differences are accepted under Oracle Forms in the GUI |
| `forms.anchor.scales` | `0.8,0.9,1.1,1.2,1.25,1.5,0.5,2.0` | Scale factors tried by the fallback |
| `forms.anchor.scale.min.similarity` | `0.88` | Minimum score for a resized match (guards against false positives) |
| `browser.accept.insecure.certs` | `true` | Ignore invalid/self-signed SSL certificates in Chrome/Edge |
| `web.timeout.seconds` | `15` | Playwright default action/wait timeout |
| `forms.timeout.seconds` | `45` | Wait for the Forms window |
| `testdata.dir` | `src/test/resources/testdata` | Folder for CSV data files used by data-driven steps (`organization,item,expected`); files cannot be read from outside it |
| `item.query.result.timeout.seconds` | `10` | Seconds to wait for Forms to show the item or the "no records" message after a Master Items query |
| `forms.results.max.pages` | `6` | Extra Page Down reads of Item Search results when expected items are not visible yet |
| `forms.agent.enabled` | `true` | `true` = attach the read-only Forms UI agent so page objects read real field values/windows instead of OCR; `false` = default image + OCR behaviour (nothing is attached). If the agent cannot attach, page objects fall back automatically |
| `forms.agent.vm.patterns` | `com.sun.javaws.Main,net.sourceforge.jnlp,com.openwebstart,oracle.forms.engine.Main` | Command-line fragments that identify the Forms client JVM to attach to |
| `forms.agent.work.dir` | `target/forms-agent` | Where the generated agent jar and port file are written |
| `forms.agent.connect.timeout.seconds` | `15` | Wait for the agent to start listening after attach |
| `forms.agent.retry.seconds` | `15` | Pause before retrying after a failed attach to the same Forms JVM |
| `probe.snapshots` | `3` | How many times the `@probe` (Discover client) scenario reads the Forms screen to learn its components |
| `record.dir` | `recordings` | Where recordings and their generated drafts are saved (git-ignored) |
| `playback.indicator.enabled` | `true` | Shows an "automation test in progress" badge on the desktop (also over the Forms applet) and a banner in the browser page while a scenario runs, with a **■ Stop** button that fails the current step with "Test stopped by the user" and skips all remaining scenarios; never shown when `browser.headless=true` |
| `playback.indicator.position` | `top-right` | Badge corner: `top-right`, `top-left`, `bottom-right`, `bottom-left` or `off` |
| `record.max.minutes` | `60` | A recording stops by itself after this long |
| `ai.enabled` | `false` | (Also in the GUI: Settings → Local AI, which lists the installed Ollama models.) Ask a local Ollama model to explain failures the rule catalog is unsure about (report "Healing analysis"; suggestions only, never auto-applied) |
| `ai.provider` | `ollama` | Where the AI runs, for the step helper, healing analysis and vision naming: `ollama` (this computer) or `copilot` (GitHub Copilot through its SDK, a cloud service: what is asked leaves this machine; secrets are masked, other values go as recorded). Needs `ai.enabled=true`. Settable on the AI page |
| `ai.copilot.model` | `gpt-4.1` | Copilot text model (pick from the list on the AI page) |
| `ai.copilot.vision.model` | `gpt-4.1` | Copilot model that can read pictures, for vision naming |
| `ai.copilot.allow.plaintext` | `false` | When the Copilot CLI cannot keep the sign-in in the OS keychain, allow it to keep it in a plain file under `~/.copilot/` |
| `ai.ollama.url` | `http://localhost:11434` | Ollama endpoint; must be loopback |
| `ai.model` | `gpt-oss` | Ollama model tag as listed by `ollama list` (`ollama pull gpt-oss`) |
| `ai.timeout.seconds` | `60` | Per-request timeout; on timeout the rule-based diagnosis is used |
| `ai.max.calls` | `10` | Cap on LLM calls per report |
| `ai.vision.enabled` | `false` | Name Forms controls that the agent and OCR could not name, with a local vision model (recording and RenameClicks only) |
| `ai.vision.model` | `gemma4` | Ollama tag of a model that can read pictures (`ollama show <tag>` lists `vision`); `ai.model` (gpt-oss) cannot |
| `ai.vision.timeout.seconds` / `ai.vision.max.calls` | `90` / `30` | Per-call timeout and cap per recording |
| `record.screenshots` | `true` | Save a screenshot after each recorded action in `recordings/<name>/shots/` (skipped when a secret is involved); shown in the GUI step list |
| `forms.change.org.max.attempts` | `3` | Max attempts of the whole change-organization sequence before the step fails with a clear message |
| `forms.os` | `auto` | OS the key/mouse behaviour is chosen for: `auto` (detect), `mac`, `windows`, `linux` |
| `forms.keys.alt.mnemonics` | `auto` | Whether Forms' Alt+letter button shortcuts are used: `auto` = yes except on macOS (Option+letter types a character there), or force `true`/`false` |
| `forms.navigator.open.method` | `auto` | How a Navigator entry is opened: `auto` (click + Alt+O, then double-click, where Alt mnemonics work; double-click on macOS), `double-click`, or `click-open` (click, verify it is selected via the Forms agent, press Alt+O) |
| `forms.navigator.open.max.attempts` | `3` | Tries to open a Navigator entry before the step fails with a clear message |
| `forms.navigator.open.confirm.seconds` | `8` | Seconds to wait for the opened function (LOV / Find Items / results); also the anchor search time on retries |
| `forms.navigator.select.confirm.seconds` | `3` | `click-open` only: wait for the Navigator to show the clicked entry as selected |
| `forms.lov.reselect.max.attempts` | `3` | How often the Organizations LOV may reappear while reopening Item Search before the attempt is abandoned |
| `forms.lov.select.max.moves` | `3` | Organizations LOV (agent on): rounds of Down/Up corrections until the highlight is on the requested organization; if it cannot be confirmed the OK button is clicked instead |
| `forms.lov.select.confirm.seconds` | `8` | Organizations LOV (agent on): wait for the rows to show the organization and for the LOV to close after Enter |
| `forms.default.similarity` | `0.85` | SikuliX match threshold (can be overridden per image in `manifest.properties`) |
| `forms.launcher.path` | auto-detect | Path to OpenWebStart or `javaws` |
| `reuse.oaf.session` | `true` | Keep the browser and its EBS login open between scenarios; if a window for `app.base.url` is already open and signed in, go to its Home Page instead of logging in again. `false` = fresh browser per scenario |
| `reuse.oaf.debugger.address` | blank | Attach to a browser you already opened with `--remote-debugging-port` (e.g. `localhost:9222`) so a new run reuses its tabs/login. Never closed by the framework |
| `oaf.home.path` | `/OA_HTML/OA.jsp?OAFunc=OAHOMEPAGE` | Home Page opened when reusing a signed-in session |
| `reuse.forms.session` | `false` | `false` = launch a fresh Forms client every scenario (deterministic). `true` = reuse a running client for `app.base.url` (faster locally), but a passing run leaves Forms on its last screen, so the next run may not find the Navigator |
| `reuse.forms.require.instance.match` | `true` | Only reuse a Forms client whose command line or `.jnlp` names the `app.base.url` host; `false` reuses any running Forms client when the instance can't be determined |
| `forms.launch.enabled` | `true` | Set `false` to download the JNLP without launching it |
| `forms.launcher.mode` | `java8` | `java8` = Oracle Java 8 `javaws`; `openwebstart` = OpenWebStart; `auto` = OpenWebStart first, Java 8 if the Forms window does not appear (one retry) |
| `forms.handler.mode.file` | `~/Library/Application Support/FormsLauncher/mode` | File the macOS router app reads to choose the runtime for `jnlps://` links |
| `audit.before.click` / `audit.after.step` | `true` / `false` | Audit screenshot timing |
| `audit.max.width` / `audit.keep.runs` | `1280` / `10` | Downscales report attachments and prunes old `target/audit-screenshots/` runs |

Passwords are masked in all logs, and no audit screenshot is taken while a secret is being typed.

---

### How recorded Forms actions are replayed (by OS)

The framework detects the OS and what is installed at run time and logs one line per run (`Forms replay routes on ...`).
Nothing needs configuring; the settings below only override the detection.

| Recorded action | macOS (applet) | Windows / Linux |
|---|---|---|
| Typing in a named field | Agent focus, then real key events | same |
| Menu command with a known key (View > Query By Example > Enter / Run, File > Save, plus `forms.menu.shortcuts`) | Menu clicks: OCR of the menu text, else the recorded position. Keys are skipped because macOS takes F11 / Ctrl+F11 | The key (F11, Ctrl+F11, Ctrl+S), then OCR, then position |
| Menu command, tab or icon with no known key | OCR of its text, else the recorded position | same |

- The agent cannot click: it only focuses fields and reports the Forms window position. OCR and position clicks need that
  position, so with `forms.agent.enabled=false` menu, tab and icon clicks are not replayed (a warning says so).
- **Naming at record time:** Forms menus, tabs and icons have no accessible text, so while you record the recorder keeps the
  last few desktop frames in memory, and for each unnamed click reads the text under the pointer from the frame taken
  just before it (the menu is still open there). That text becomes the step's name (`clicks "Edit" at position ...`),
  which is what replay OCR looks for. Frames are never written to disk; nothing is named when OCR reads nothing or the
  text looks like a secret, and that click then replays by position only.
- OCR needs `tesseract` on the PATH. Without it the position is used. An OCR match is accepted only when it is within
  `forms.ocr.max.distance` of the recorded position, so the same word elsewhere on screen is not clicked by mistake.
- A position is stored relative to the main Forms window (never an absolute screen coordinate) and must lie inside it;
  re-record when the window size changes.
- Overrides: `forms.keys.function=true|false` (default `auto`, off on macOS), `forms.ocr.click`, `forms.os`.
- Drafts keep both the key and the click positions in one step, so a draft recorded on a Mac replays correctly on Windows.
- Every click goes through the audit hook, and the log says whether it came from OCR or the position.

### Forms UI agent (optional, on by default)

Image matching and OCR are sensitive to scaling, themes and fonts. The Forms UI agent reads the Forms client's
real components (windows, field labels and values, buttons, focus) from inside its JVM, so no pixels are involved.

- Source: `src/agent/java` (Java 8 - the Forms client JVM). It is compiled by `./mvnw compile` and packaged into a jar
  at run time by `FormsAgentClient`; nothing extra to install.
- It is **read-only** (never clicks or types), listens on loopback only, and requires a random per-session token.
- Requirements: tests run on a **JDK** (not a JRE) as the **same OS user** as the Forms client (on Windows also the
  same elevation level - do not run the tests as administrator against a normal-user Forms window).
- Turn it off with `-Dforms.agent.enabled=false` (or in `config.local.properties`): page objects then use image
  matching + OCR exactly as before. If attach fails while enabled, a WARN is logged and the same fallback applies.
- Page objects use it through `FormsAgentClient.snapshot()` / `FormsSnapshot` (see `PoItemSearchPage.readResultsText`).

## Control panel (GUI)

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

### Running a scenario with a data file (several lines)

In **Run tests**, press **With data file** next to a scenario and attach an Excel (`.xlsx`, `.xls`) or CSV file with a header row and one record per row. Map the columns to the typed fields, check the steps that repeat for each row, and run. Each further row starts a new record (Down, "Next Record") before the line steps; the steps after them, such as Commit, run once. The recorded feature is not changed: the run uses a generated copy in `target/data-run/`, and the mapping is saved under `src/test/resources/testdata/mappings/`. Pick a **group column** (any name; one containing "group" is picked for you) to make one document per value; without it the file makes one document. At most 200 rows.

Optional **responsibility** and **menu function** columns (function written as `Menu > Submenu > Function`, any depth; `->` also works) replace the recorded menu clicks for a group; blank cells keep the recorded ones.

Each group is its own scenario with its own sign-in. A status bar error after a line stops that group before Commit, and the next group still runs. Data runs are never retried automatically, and a group whose Commit was pressed is not offered for rerun. Results per row (result, saved, captured numbers, error) are shown in **Run tests**, and written to `data-rows.csv` and `data-rows.html` beside the report.

## Project layout

```
.agent/skills/                 Agent skills (pattern matching, BDD authoring, end-to-end workflow)
AGENTS.md                      Rules and workflow for coding agents
scripts/desktop-helper.(sh|cmd) Desktop CLI: info | screenshot | crop | find | click | type | key
scripts/forms/                 Forms launch helpers (open-jnlp-java8.sh, forms-launcher-router/)
docs/                          PROJECT_OVERVIEW.md, sample report
src/main/java/com/centroid/testautomation/
  core/                        Waits, ScenarioContext (shared utilities)
  core/config/                 ConfigManager, Platform
  core/web/                    DriverManager, BaseWebPage
  core/forms/                  SikuliManager, JnlpLauncher, FormsAgentClient, FormsSnapshot, BaseFormsPage, ImageManifest,
                               AnchorScaler, AnchorProfile, FormsKey, FormsLaunchMode, DesktopAgentHelper,
                               FormsApplicationErrorException, FormsElementNotFoundException, MissingVisualAnchorException
  core/report/                 AuditScreenshotManager, ModernHtmlReportGenerator, SecretMasker
  pages/web/                   OAF page objects (Playwright)
  pages/forms/                 Forms page objects (SikuliX), security dialog handler, FRM-/APP- error detector
src/main/resources/report/     report-template.html & report.css (offline Tailwind + DaisyUI report)
src/test/java/com/centroid/testautomation/
  runners/RunCucumberTest      The single JUnit entry point (Surefire)
  stepdefs/                    Step definitions, Hooks, TestContext (PicoContainer DI)
src/test/resources/
  features/                    Gherkin (.feature)
  images/forms/<app>/<module>/       Visual anchors + manifest.properties
  mock-oaf/                    Offline OAF replica for @selftest
  config*.properties           Configuration
```

## Adding a new test

Follow `.agent/skills/test-workflow/SKILL.md`. In short:

1. Write a declarative `.feature` file (see `.agent/skills/cucumber-bdd-generator/SKILL.md`).
2. Capture the Forms anchors (see `.agent/skills/forms-pattern-matcher/SKILL.md`).
3. Add `pages/forms/<Module>Page extends BaseFormsPage` and/or `pages/web/<Page> extends BaseWebPage`.
4. Add one `stepdefs/<Module>Steps` class that only calls page objects.
5. Run the dry-run, then `@selftest`, then the live run, and review the report.

## Troubleshooting

| Symptom | Fix |
|---------|-----|
| `No Java Web Start launcher found` | Install OpenWebStart or set `forms.launcher.path`. The error message lists every location checked. |
| JNLP stays `Unconfirmed *.crdownload` | A Chrome policy is blocking downloads. Ask IT to allow `DownloadRestrictions=0` for the test profile. |
| Forms opens then closes under OpenWebStart (Java 11) | Run `scripts/forms/forms-launcher-router/install.sh`, set the app as the `jnlps` handler (Firefox: Settings > Applications; Chrome: allow it when prompted), add the EBS host to Java's Exception Site List, and keep `forms.launcher.mode=java8` (default) so Forms runs on Oracle Java 8. |
| Forms window never appears | Check `target/logs/forms-launcher.log`. In OpenWebStart Settings, select a Java 8 JVM and trust the EBS certificate. |
| `Visual anchor ... is missing` | Capture it (see `images/forms/ebs/login/README.md`). |
| Anchor found manually but not by the tests | Check scaling and resolution against `manifest.properties`. Re-capture, or lower the anchor's `similarity` slightly (not below 0.75). |
| `Mouse not useable (blocked)` on macOS | Grant Accessibility and Screen Recording, then restart the terminal or IDE. |
| `UnsatisfiedLinkError` / `libsLoad` from `Finder` on a Mac | An arm64 JVM can't load SikuliX's OpenCV. Switch to an x86_64 JDK 17 (see Prerequisites). |
| Forms is open and usable by hand, but the test times out with "Oracle Forms window did not appear" | Check in order: (1) `scripts/desktop-helper.sh info` shows no "Intel-only OpenCV" warning (use the x86_64 JDK 17); (2) `scripts/desktop-helper.sh find <anchor>` succeeds with Forms visible, otherwise re-crop the anchor from the live Java 8 window; (3) Forms is not behind Chrome (macOS 14+ stops background apps taking focus; look for `Activated Forms/Java GUI app(s)` in `target/logs/test-run.log`); (4) Screen Recording and Accessibility are granted to the terminal or IDE running Maven (a System Events `-25211` error means Accessibility is missing). Java 8 launch output is in `~/Library/Logs/FormsJava8/javaws.log`. |
| `No text read from Item Search results (Forms agent and OCR)` | The Forms agent did not attach (or is off) **and** OCR returned nothing. Check `which tesseract` (install it, see Prerequisites), or fix the agent: look for `Could not attach the Forms agent` in `target/logs/test-run.log`. |
| `Could not attach the Forms agent to JVM ...` | Run the tests with a **JDK** (not a JRE), as the **same OS user** as the Forms client (on Windows also the same elevation level, not "Run as administrator" against a normal Forms window). Check `forms.agent.vm.patterns` matches the Forms JVM's command line (`jcmd -l` shows it). Until it attaches, steps that find a field, button or position through the agent fail; only steps with their own image anchor or OCR path, and key presses, still work. |
| The agent changed but Forms behaves as before | An already running Forms JVM keeps the old agent class. Restart Forms (each test run starts a fresh one). |
| Change organization loops or picks the wrong function/organization | Limits are `forms.change.org.max.attempts`, `forms.navigator.open.max.attempts` and `forms.lov.reselect.max.attempts` (3 each); the step then fails with a clear message. `forms.navigator.open.method` switches between `double-click` (default) and `click-open`. The wrong-organization check needs the agent. |
| Java security prompt blocks the launch | Capture the `images/forms/ebs/security/` anchors, or pre-trust the certificate in OpenWebStart. |

Oracle certifies EBS Forms clients on Oracle's JRE. OpenWebStart is OpenJDK-based and generally works with EBS 12.2. If your support policy requires Oracle JRE 8, set `forms.launcher.path` to its `javaws`.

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
