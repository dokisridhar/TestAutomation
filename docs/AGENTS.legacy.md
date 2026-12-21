# AGENTS.md — Operating Manual for Coding Agents

This repository automates **Oracle E-Business Suite R12.2** tests across two tiers: **OAF** (HTML, Selenium) and **Oracle Forms** (Java Web Start, SikuliX). It uses Cucumber BDD on Java 17. Read this file fully before changing anything. The setup details for people are in `README.md`.

---

## 1. Agent team and responsibilities

One agent may play several roles, but it must follow each role's rules while acting in it.

| Role | Owns | Must not |
|------|------|----------|
| **Lead Architect / Orchestrator** | `pom.xml`, `core/`, `runners/`, `Hooks`, `TestContext`, CI, dependency versions, this file | Add a dependency without checking its transitive tree (`./mvnw dependency:tree`); weaken the rules in §3 without the user's explicit approval |
| **SDET-Web** | `pages/web/`, `BaseWebPage`, `DriverManager` browser options and `.jnlp` download handling, `mock-oaf/` | Put locators anywhere except `pages/web/`; use `Thread.sleep` |
| **SDET-Forms** | `pages/forms/`, `BaseFormsPage`, `SikuliManager`, `JnlpLauncher`, `images/forms/<app>/`, `manifest.properties` | Use absolute screen coordinates (window-relative positions are allowed only as rule 3 describes); search the full screen once a window anchor is known; commit an anchor without a manifest entry |
| **SDET-Mobile** | `pages/mobile/`, `BaseMobilePage`, `MobileDriverManager` | Use `Thread.sleep`; put Appium locators in step definitions |
| **Tooling / GUI** | `ui/`, `core/run/`, `core/record/`, `core/learn/`, `scripts/test-ui.*` | Put test, locator or Forms logic in `ui/`; start more than one job at a time; return or log credentials |
| **QA-BDD** | `src/test/resources/features/`, step wording | Write mechanical steps (clicks, keys, images, waits) in Gherkin. Exception: generated `@recorded @wip` drafts may be mechanical until QA-BDD rewrites them and removes `@wip` |

Workflow: QA-BDD writes the scenarios (or reviews a recorded draft) → the Architect confirms the plan → SDET-Web and SDET-Forms implement → the Architect runs the Definition of Done (§5).

## 2. Skills (in `.agent/skills/`)

Load the matching skill before starting the task:

| Skill | Use when |
|-------|----------|
| `build-test-case/SKILL.md` | **Primary entry-point for building any new EBS test case.** Runbook intake (Word, Markdown, videos, screenshots), variation discovery, planning, >5x loop-breaker pauses, and browser report validation. |
| `test-workflow/SKILL.md` | **End-to-end implementation & verification checklist** (also used for test changes/maintenance). |
| `cucumber-bdd-generator/SKILL.md` | Writing or reviewing `.feature` files |
| `forms-pattern-matcher/SKILL.md` | Anything involving Oracle Forms screens: asking the user for screenshots, analysing them, cropping anchors, choosing keyboard shortcuts, debugging failed matches |

## 3. Rules (non-negotiable)

1. **Anchors must match the display they run on.** 100% display scaling is preferred, but not required: Retina/HiDPI (e.g. macOS at 200%) is supported as long as the anchors were captured at the same scale. Every anchor records scale, resolution and OS in `manifest.properties` (the `desktop-helper crop` command does this automatically), and anchors live in per-environment profiles (`mac-java8-200`, see `AnchorProfile`). The run warns per anchor when its captured scale differs from the current display, and `forms.anchor.scale.fallback` retries with resized copies. Re-capture anchors when the scale, resolution, Java runtime or font size changes. **Apple Silicon:** SikuliX 2.0.5 ships Intel-only OpenCV, so Forms replay needs an x86_64 JDK 17 (Rosetta); `scripts/test-ui.sh` selects it automatically, and `SikuliManager` fails fast on an arm64 JVM. Recording does not use SikuliX, so it works on arm64.
2. **Web, Forms, and Mobile stay separate.** `pages/web` and `core/web` never import SikuliX or Appium (enforced by `PackageBoundaryTest`), `pages/forms` never imports Selenium or Appium, and `pages/mobile` never imports SikuliX. A step class may combine tiers only through page objects.
3. **No absolute screen coordinates** in framework or page code. Regions come from an anchor match (`grow`, `below`, `right`, `regionFromAnchorToScreenEdge`). Fallback order for a Forms control: keyboard (rule 5), agent name/focus, image anchor, OCR of the control's text inside the Forms window (`clickByTextOrPosition`, nearest to the recorded position), and only then a **window-relative position** (`BaseFormsPage.clickRelativeToWindow`). That position is recorded relative to the main Forms window; at run time the agent reports where the window is (`WINDOW_BOUNDS`), the point must lie inside the window (and the active region), and the click goes through the audit hook (rule 11) and is logged at INFO so the report shows which clicks used a position. It needs `forms.agent.enabled=true`; without the agent it fails with a hint to add a shortcut or anchor (rule 10). Re-record when the window size changes. The desktop-helper CLI, an exploration tool, may use raw coordinates.
4. **Every SikuliX search is confined to an active sub-region** (`BaseFormsPage.activeRegion()`). Searching the whole screen is allowed only for windows or dialogs that appear before the Forms window exists. A window-relative click (rule 3) counts as confined: its target must lie inside the active region.
5. **Use the keyboard first in Forms.** Use `FormsKey` (Tab, Ctrl+S, F11/Ctrl+F11, Ctrl+L, F4…) whenever a keyboard path exists. Click an image only when no keyboard path exists.
6. **No unbounded waits.** Use `WebDriverWait`/`FluentWait`, `Waits.until`, or SikuliX `wait`/`exists` with a timeout. `Waits.pause` (capped at 5s) is only for inter-key typing delays and polling loops that also have a deadline (e.g. the recorder's `record.max.minutes`).
7. **Steps are declarative.** Step definitions call page-object methods; they contain no locators, image names, keys or waits.
8. **Secrets never appear in code, Gherkin, logs or screenshots.** Use `typeSecret(...)`. Credentials come only from environment variables or the git-ignored `config.local.properties` (the GUI Settings tab writes that file; the password is write-only). `config.properties` must not contain real or default credentials.
9. **Single-threaded.** There is one desktop and one keyboard, so never enable parallel execution. The GUI enforces this too: one job (run, probe or recording) at a time.
10. **Forms agent is optional; the image/OCR path must always work.** With `forms.agent.enabled=true` page objects may read the Forms UI, and act on it (the only agent action is `FOCUS`; typing still uses real key events), through `FormsAgentClient`. With it off or unavailable, every Forms page object must still work through image/OCR. Agent code must never log field values that are secrets, and every agent action must call the pre-action audit hook (rule 11) just like a click or keystroke. The agent stays a Java 8, single-purpose jar loaded into the Forms client JVM.
11. **Report evidence is automatic.** Never remove the pre-action audit hooks (`BaseWebPage.click/type`, `SikuliManager.click/typeSafe/sendShortcut`). New interaction helpers must call `AuditScreenshotManager.before*Action` too.
12. **Configuration is discovered, not hand-maintained.** Client/Java details (versions, JVM flags, attach method, component class mappings) are detected at run time and written to the git-ignored `.ta-profile/` (`learned.properties` via `core/learn/LearningStore`, `profile.properties`, and `last-discovery.properties` for the GUI summary). Entries are `heuristic`, `confirmed` or `suspect`, scoped to an environment fingerprint, and never contain secrets or field values. Learned knowledge may change how elements are found or read, never what is asserted. Failures are classified (`FailureClassifier`); only learnable ones trigger an automatic rerun, capped by `RetryPolicy` (one retry per distinct learned change, three attempts per scenario). The report must show every attempt, and heuristic or auto-added settings must be listed, not hidden.
13. **Everything the GUI does goes through `core/`.** The GUI (`ui/`) only starts jobs (`JobManager`), reads state and shows the report; it contains no test, locator or Forms logic, never imports SikuliX or Appium, and runs at most one job at a time (rule 9). It listens on loopback only, requires its session token and a loopback `Host`, and never returns credentials (the password setting is write-only). Run input is validated (`MavenCommand`) and only processes the GUI started are ever stopped. Recordings never contain secrets (`SecretLabels`, masked at the source and again on save); generated drafts are tagged `@recorded @wip`, never overwrite files (`Promoter`), and keep locators in `pages/web`, Forms mechanics in `pages/forms`, and secrets in configuration read through `typeSecret`.
14. **Planned, not yet implemented: optional Playwright web engine.** Today the web tier is Selenium only (`core/web`, `pages/web`). A `web.engine=selenium|playwright` switch (default `selenium`) is under evaluation. Selenium stays regardless, because Appium depends on it. The Forms tier (SikuliX, `FormsAgentClient`) is never replaced by Playwright; it cannot drive Java Web Start or applet windows. Until the engine exists, do not describe it as available. Once it does, these rules apply, and an agent must not enable the engine without all of them in place:
    - **Secrets:** tracing, video and HAR are **off by default** (`playwright.trace`, `playwright.video` = `off`). If enabled, tracing must never record secrets: no tracing, video or screenshots while `typeSecret` runs (stop the chunk or pause around it), and password fields masked (`mask` option on screenshots; no DOM snapshots containing the value). Fill secrets with `Locator.fill` only from `typeSecret`; never log the value, never pass it to `page.evaluate`, and do not enable Playwright `DEBUG`/`pw:api` logging, which prints action arguments. Trace zips, videos and HARs are git-ignored derived data under `target/`, and the report must note when they were captured. Check a real trace for the credential value before approving the feature.
    - **Audit hooks (rule 11):** the Playwright page base class must call `AuditScreenshotManager.before*Action` on every click and type, exactly as `BaseWebPage` does. Trace and video supplement the audit trail; they never replace it.
    - **Waits (rule 6):** Playwright auto-wait and `setDefaultTimeout` count as bounded waits. Never `page.waitForTimeout` (it is a `Thread.sleep`).
    - **JNLP:** downloads use `page.waitForDownload` into `downloads.dir`. The `jnlps://` protocol launch needs real Chrome (`setChannel("chrome")`) with the OS handler registered, and must be proven with a live OAF-to-Forms run before the engine is called supported.
    - **Boundaries (rule 2):** `PackageBoundaryTest` must forbid `com.microsoft.playwright` in `pages/forms`, `core/forms`, `pages/mobile` and `core/mobile`, and keep SikuliX and Appium out of `core/web` and `pages/web`.
    - **Dependency (Architect):** add `com.microsoft.playwright:playwright` only after `./mvnw dependency:tree` is reviewed. It is Apache-2.0; the browsers it downloads have their own licences. Browser download may be blocked in locked-down networks (`PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD`, `PLAYWRIGHT_DOWNLOAD_HOST`), so use installed Chrome there.

15. **Failure intelligence, healing and human-in-the-loop (HITL), partly implemented.** Implemented: rule-based diagnosis (`core/learn/FailureDiagnoser`, EBS `FRM-`/`APP-`/`ORA-` catalog), the report's "Healing analysis" block, and the optional Ollama analyst (`core/ai`: `AiSettings`, `OllamaClient`, `FailureAnalyst`), configurable in the GUI under Settings → Local AI, which lists installed models from Ollama `/api/tags` through `GET /api/ai/models`. Still planned: the knowledge base of confirmed remedies, applying auto-corrections, and HITL. Do not describe these as available. These rules apply:
    - **Diagnose:** on failure, collect evidence (audit screenshot, `FormsAgent` snapshot, OCR text inside the active region, log tail, step) and classify the cause: *locator/anchor drift*, *EBS application error* (`FRM-`, `APP-`, `ORA-` messages, errored concurrent request), *test-data issue* (missing supplier/item, closed period), *environment* (session timeout, JNLP/Java, network) or *probable defect*. Classification lives in `core/learn` (extending `FailureClassifier`), never in `ui/`.
    - **Explain:** each failure gets a plain-language finding (cause, evidence, confidence, suggested remedy) in the report and the GUI.
    - **Knowledge base:** known signatures → remedies are stored in the learning store (rule 12), versioned, scoped to the environment fingerprint, and marked `heuristic`/`confirmed`/`suspect`. Never store secrets or field values.
    - **Healing analysis and auto-correction:** a remedy is applied automatically only when it is known, high-confidence and changes *how* an element is found or reached (re-locate locator/anchor, alternate keyboard path, retry after a transient timeout), within `RetryPolicy` caps. Anything that changes *what* is asserted, the business data or the flow is never automatic; it becomes a suggestion or a HITL prompt. The report shows a healing section: what failed, what was tried, what was applied, and whether it succeeded.
    - **Human in the loop:** at decision points (unknown failure, low-confidence heal, missing data) the run may pause and post a prompt (with screenshot and options such as Accept / Re-capture / Skip / Fail) through a `core/` decision broker; `ui/` only renders it. Every prompt has a **default action and a bounded timeout** (rule 6), so runs never hang. `hitl.mode=off|prompt` (default `off`; CI always `off`, applying defaults immediately); `hitl.timeout.seconds` (default `120`). Answers feed the knowledge base (Accept → `confirmed`, Reject → `suspect`). The report records each decision, who made it, and whether the default was used. One pending prompt at a time (rule 9).
    - **Optional local LLM (Ollama):** an LLM may summarise failures, rank likely causes and propose remedies; it never decides assertions and its output is always labelled as a suggestion. It is **off by default** and local only: `ai.enabled=false`, `ai.provider=ollama`, `ai.ollama.url=http://localhost:11434` (loopback only; reject non-loopback hosts), `ai.model=gpt-oss` (any installed Ollama tag), `ai.timeout.seconds=60`, `ai.max.calls=10`. The LLM is consulted only when the rule catalog is not HIGH confidence, and its findings are never auto-healable. Call Ollama's HTTP API with the JDK `HttpClient` (no Python, no new runtime, no SDK dependency without Architect review). Every prompt passes through `SecretMasker` first; never send credentials, passwords or masked fields, and never log full prompts at INFO. If Ollama is down, slow or returns invalid output, fall back silently to the rule-based diagnosis; the run outcome never depends on the LLM. Include unit tests for prompt masking, response parsing and fallback.

Known gap: `PackageBoundaryTest` checks import statements, so fully qualified `org.openqa.selenium.TimeoutException` references in `pages/forms/PoItemSearchPage` are not caught. Rule 2 intends that `pages/forms` has no Selenium dependency; fix this before relying on the boundary.

## 4. Repository map

```
AGENTS.md / README.md / pom.xml / mvnw(.cmd)
.agent/skills/{build-test-case, test-workflow, cucumber-bdd-generator, forms-pattern-matcher}/SKILL.md
.github/workflows/ci.yml            compile + dry-run + @selftest (headless, no EBS)
scripts/test-ui.(sh|cmd)            starts the local control panel (GUI)
scripts/desktop-helper.(sh|cmd)     agent eyes and hands: info | screenshot | crop | find | click | type | key
scripts/forms/                      open-jnlp-java8.sh, forms-launcher-router/
docs/                               PROJECT_OVERVIEW.md (human overview), example report
src/main/java/com/centroid/testautomation/
  agent/       (src/agent/java) FormsAgent - Java 8, read-only UI probe injected into the Forms client JVM
  core/        Waits, ScenarioContext (shared utilities)
  core/learn/  LearningStore, LearnedEntry, Learned, ClientProfile, JnlpInspector, ChangeJournal, FailureClassifier,
               RetryPolicy, ComponentKindGuesser, AgentErrorAdvisor (self-configuration)
  core/run/    RunOrchestrator, MavenAttemptRunner, MavenCommand, FailureLog, AttemptMerger, ReportAssembler (runs + auto-rerun)
  core/record/ Recording, RecordingAnalyzer, RecordingGenerator, Promoter, RecordSession, RecordingOverlay (record -> draft feature/pages/steps; on-screen REC indicator)
  ui/          UiMain, UiServer, JobManager, JobLog (persisted to .ta-profile/last-job.log), LocalSettings, FeatureCatalog (local web GUI; calls core, contains no test logic)
  core/config/ ConfigManager, Platform, AppProfile (application under test: app.id, apps/<id>.properties, apps/apps.txt)
  core/web/    DriverManager, BaseWebPage
  core/forms/  FormsAgentClient, FormsSnapshot, SikuliManager, JnlpLauncher, BaseFormsPage, ImageManifest, AnchorScaler,
               AnchorProfile, FormsKey, FormsLaunchMode, DesktopAgentHelper, FormsApplicationErrorException,
               FormsElementNotFoundException, MissingVisualAnchorException
  core/mobile/ MobileDriverManager, BaseMobilePage
  core/report/ AuditScreenshotManager, ModernHtmlReportGenerator, SecretMasker
  pages/web/   AppLoginPage (interface), AppPages (picks the page by app.id); ebs/OafLoginPage, fusion/FusionLoginPage (EBS page supports both .jnlp downloads and
               browser jnlps:// protocol launches). One sub-package per application: pages/web/<app>/
  pages/forms/ebs/ FormsNavigatorPage, JavaSecurityDialogHandler, FormsErrorDetector, PoItemSearchPage
  pages/mobile/ Android page objects (Appium UiAutomator2) extending BaseMobilePage
src/main/resources/report/
  report-template.html          Tailwind + DaisyUI dark-theme report template
src/test/java/com/centroid/testautomation/
  runners/RunCucumberTest            the only Surefire entry point (default tag @Smoke)
  stepdefs/  Hooks (pre-/post-scenario browser & Forms cleanup), TestContext (PicoContainer),
             LoginSteps, PoSteps, SelfTestSteps
src/test/resources/
  features/*.feature                 one feature per business capability
  images/forms/<app>/<module>/*.png        visual anchors; metadata in images/forms/<app>/manifest.properties
  mock-oaf/                          offline OAF replica for @selftest
  config.properties (+ -dev/-uat, local.example), cucumber.properties, logback-test.xml
```

Application under test: the app is chosen with `app.id` (default `ebs`; GUI header selector). Never hardcode an application name in framework code: use `AppProfile` (display name, tag, tiers) and the per-app connection keys `app.<id>.base.url|username|password` (read as `app.base.url` etc.). Features carry the app tag (`@EBS`, `@Fusion`); a new application needs `apps/<id>.properties`, an entry in `apps/apps.txt`, and a `pages/web/<id>/` login page implementing `AppLoginPage`, registered in `AppPages`.

Naming conventions:
- Features: `<module>_<capability>.feature`. Tags: `@Smoke`, `@Regression`, a module tag (`@GL`, `@PO`, `@SysAdmin`, `@Mobile`), `@selftest` (runs offline), `@wip` (excluded from the dry-run gate).
- Forms pages: `pages/forms/<app>/<Module><Form>Page extends BaseFormsPage` (today `pages/forms/ebs/`), with anchors in `images/forms/<app>/<module>/`.
- Mobile pages: `pages/mobile/<App><Screen>Page extends BaseMobilePage`, using `AppiumBy` locators and `tap`/`type`/`typeSecret`/`scrollToText`.
- Anchors: `<screen>_<element>_<kind>.png`, e.g. `po_header_window_anchor.png`, `po_save_button.png`.
- Step classes: `stepdefs/<Module>Steps`, one per feature area, with `TestContext` injected through the constructor.

## 5. Definition of Done (run every step; never report success on an unrun change)

```bash
./mvnw -q clean test-compile                                                     # 1. compiles
./mvnw test -Dcucumber.execution.dry-run=true -Dmaven.test.failure.ignore=false \
            -Dcucumber.filter.tags="not @wip"                                    # 2. every step has glue
./mvnw verify -Dcucumber.filter.tags=@selftest -Dbrowser.headless=true           # 3. framework self-test
./mvnw verify -Dcucumber.filter.tags="@YourNewTag"                               # 4. live run (if EBS reachable)
```

Changes to `ui/`, `core/run`, `core/record` or `core/learn` also need unit tests (steps 1-3 run them) and, for the GUI, a smoke test: start `scripts/test-ui.sh`, call `/api/status` with the printed token, run `@selftest` through `/api/run`, then stop only the process you started. Changes to the Forms agent need `FormsAgentProtocolTest` to pass and must stay a single Java 8 class.

5. **Review the audit trail.** Open `target/cucumber-html-reports/index.html` (which pairs with `target/cucumber-html-reports/images/` as a zippable bundle), expand the scenario(s), and use **Walk through screenshots** plus `target/audit-screenshots/<run>/<scenario>/`. Confirm that each pre-action screenshot shows the expected screen and the outlined target. View the PNGs; don't just count them.
6. Generated drafts: compile them with the project (lint on) and run the `@recorded` dry-run before reporting a generator change as done.
7. If step 4 isn't possible (no EBS or desktop access), say so explicitly and list what the user must run.

## 6. Coding standards

- Java 17: `record`, `switch` expressions, `var` for obvious local types. Code must compile without warnings (`-Xlint:all,-processing,-serial,-try`).
- Use SLF4J only (`LoggerFactory.getLogger`), never `System.out`, except in the CLI's stdout contract. The GUI and recorder processes log to the console through `src/main/resources/ui/logback-ui.xml`, never to the test run's log files. Log intent at INFO and match details at DEBUG.
- Page-object methods are business verbs (`enterSupplier`, `saveOrder`), not mechanics (`clickImage3`). Return values or `boolean`s; assert only in step definitions.
- Throw specific exceptions with remediation hints (see `MissingVisualAnchorException` and `FormsElementNotFoundException`).
- Keep configuration in `config.properties`, never as magic numbers. Every new key gets a default and a README row.
- Use explicit-wait helpers from the base classes. Don't add a new wait utility.
- Add unit tests for real logic: parsing, classification, retry bounds, generation, request validation, security checks. Screen behaviour is verified through `@selftest` and the live runs.
- Anything learned, recorded or generated is derived data: git-ignored (`.ta-profile/`, `recordings/`), never contains secrets, and never overwrites hand-written files.
- Don't add Python or other runtimes. The project is Java-only by design.

## 7. Working with the user

- Ask before guessing on business flow, test data, responsibility names or expected outcomes. Use the planning checklist in `test-workflow`.
- For Forms screens you haven't seen, **ask for screenshots** (or capture them with `scripts/desktop-helper.sh screenshot` if you have desktop access), then analyse them as described in `forms-pattern-matcher`.
- Report what you verified, what you couldn't verify, and where the evidence is (report path and audit folder).
