---
name: build-test-case
description: Primary entry-point skill for building a new automated test case for the application under test (for example Oracle EBS or Oracle Fusion) from a user interview and runbook (Word, Markdown, videos, screenshots). Covers runbook intake, variation/Scenario Outline discovery, detailed planning, >5x loop-breaker pauses, and browser-based report sign-off.
---

> **ON HOLD:** AGENTS.md currently asks agents to look only for major technical roadblocks. The workflow, rules and checklists in this skill are not in force until AGENTS.md is rebuilt. Apply them only if the user asks.

# Build Test Case (Interview → Plan → Implement → Browser Sign-off)

Use this skill as the **primary workflow** whenever the user asks to create a new automated test case. First confirm which application it is for (`app.id`, see `src/main/resources/apps/`): its profile says which tiers apply (web, Forms, mobile), and features, page objects and anchors go under that application (`@<AppTag>`, `pages/web/<app>/`, `pages/forms/<app>/`, `images/forms/<app>/`). It coordinates with `cucumber-bdd-generator` (Gherkin rules), `forms-pattern-matcher` (Forms anchors/OCR), and `test-workflow` (verification phases).

---

## Phase 1: Runbook Intake & User Interview (ask; don't assume)

Before writing code, interview the user (using `ask_user` for structured choices) to collect:

1. **Descriptive runbooks & artifacts**:
   - Ask the user to share any runbooks, SOPs, or recordings of the flow (Markdown, Word `.docx`, PDFs, screenshots, or videos).
   - **Markdown / text / PNG screenshots**: inspect directly with `view` / `grep`.
   - **Word (`.docx`)**: extract readable text (e.g. `textutil -convert txt -stdout <file.docx>` on macOS, or `unzip -p <file.docx> word/document.xml`) before analyzing steps.
   - **Videos (`.mp4` / `.mov`)**: if `ffmpeg` is available, extract key frames into `target/agent-screenshots/` to inspect; otherwise ask the user for key screenshots or step-by-step timestamps. Never commit raw runbooks or full screenshots.
2. **Business intent & success criteria**:
   - What business rule or flow does this test protect?
   - What observable result proves it worked (status, document number, returned table rows, message)?
   - Which application (`app.id`), and within it which module, role or responsibility, and navigation path (e.g. EBS: `Purchasing, Vision Operations (USA)` → `Item Search`)?
3. **Variations & permutations**:
   - Explicitly ask whether **multiple variations/permutations** are required (e.g., different organizations, order types, item classes, or negative cases).
   - If yes, collect the table of inputs and expected outputs so the feature uses a `Scenario Outline` + `Examples` table.
4. **Environment & credentials**:
   - Target `-Denv` / URL, credentials source (never hardcode real secrets), and whether Forms runs on this machine (check `scripts/desktop-helper.sh info`).

---

## Phase 2: Detailed Plan (before coding)

Present a clear, scannable implementation plan covering:
- **Files to create/modify**: `.feature` file (`<module>_<capability>.feature`), page objects (`pages/web/`, `pages/forms/`, `pages/mobile/`), step definitions (`stepdefs/<Module>Steps.java`), `TestContext.java` getters, and expected visual anchors (`images/forms/<app>/<module>/`, or `images/forms/<app>/<profile>/<module>/` for a specific OS, Java runtime and display scale; see `forms-pattern-matcher` section 3).
- **Draft Cucumber Gherkin**: full declarative feature text (including `Scenario Outline` + `Examples` if variations apply), following `.agent/skills/cucumber-bdd-generator/SKILL.md`.
- **Implementation & verification steps**: how web (for example EBS OAF, Fusion), Forms and OCR assertions will work, starting with `@wip` until live verification passes.

Get the user's approval on the plan before editing repository files.

---

## Phase 3: Implement & Verify (with >5x Loop-Breaker)

1. Implement the `.feature` (tagged `@wip` initially), page objects, step definitions, and `TestContext` wiring.
2. Run self-verification (`compile`, `dry-run`, `@selftest`), then run the live test (`./mvnw verify -Dcucumber.filter.tags="@<Module>"`). For Forms tests on a new machine, first confirm `scripts/desktop-helper.sh info` shows the expected `anchor.profile`, no "Intel-only OpenCV" warning (Apple Silicon needs the x86_64 JDK 17), and capture any missing anchors into that profile before the first live run.
3. **Loop-breaker rule (>5 attempts on the same issue)**:
   - If you hit **5 failed attempts** on the same step, locator, visual anchor, or behavior, **STOP immediately** — do not keep retrying or burning tokens.
   - Pause and discuss with the user via `ask_user` / a concise summary:
     1. What you tried across those attempts.
     2. What the latest audit/failure screenshots (`target/audit-screenshots/...` and `target/failure-screenshots/...`) actually show.
     3. Which assumption about the application screen, test data, or business flow might be wrong.

---

## Phase 4: Browser Report Review & User Validation

1. Once the test passes, **open the generated HTML report in the web browser**:
   - Use `openBrowserPage` on `file://<repo-root>/target/cucumber-html-reports/index.html` (or `open target/cucumber-html-reports/index.html` on macOS if using the system browser).
   - Also inspect the latest `target/audit-screenshots/<run>/<scenario>/` PNGs yourself to confirm red target outlines, expected Forms windows, and no leaked secrets.
2. **Ask the user to validate** (via `ask_user`) that the report, screenshot walkthrough, and asserted business results match what they expected.
3. Only after user confirmation: remove `@wip` (if present), ensure `manifest.properties` and docs are up to date, and mark the task complete.
