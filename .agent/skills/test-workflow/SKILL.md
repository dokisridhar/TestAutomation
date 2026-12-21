---
name: test-workflow
description: End-to-end workflow for planning, writing, implementing and self-verifying a new automated test with the user, for any supported application (Oracle EBS, Oracle Fusion, ...) - from business scenario and Gherkin to page objects, step definitions, automatic verification runs and audit-trail review. Use for every new test or significant test change.
---

> **ON HOLD:** AGENTS.md currently asks agents to look only for major technical roadblocks. The workflow, rules and checklists in this skill are not in force until AGENTS.md is rebuilt. Apply them only if the user asks.

# Test Workflow: from idea to verified test

Work through the phases in order. Don't skip the verification phases, and never report a test as working unless you have run it and reviewed its audit screenshots.

```
1 Plan with user → 2 Gherkin → 3 Screen intake → 4 Implement → 5 Self-verify → 6 Live run → 7 Audit review → 8 Hand-off
```

## Phase 1: Plan with the user (ask; don't assume)

Confirm these points with the user, in one message if possible:
0. **Application:** which `app.id` (see `src/main/resources/apps/`)? The profile lists its tiers; Forms steps are only possible when it has the `forms` tier. Put new code under that application (`pages/web/<app>/`, `pages/forms/<app>/`) and tag features with its tag (`@EBS`, `@Fusion`).
1. **Business goal:** what rule or flow does this test protect? What counts as success?
2. **Module, role or responsibility and navigation path**, e.g. EBS: `Purchasing, Vision Operations (USA)` → `Purchase Orders > Purchase Orders`.
3. **Tier per step:** web (browser page, e.g. EBS OAF or Fusion), Forms (Java window; EBS only today), or Mobile (Android emulator via Appium)? Most transactional EBS R12.2 screens are Forms; Fusion is web only.
4. **Test data:** which records exist, which the test creates, and whether the data can be reused. Should the test clean up after itself?
5. **Expected result evidence:** a message, status, number or document number.
6. **Negative cases** worth covering.
7. **Environment:** which `-Denv`, and is the application reachable from this machine? Is there an interactive desktop for Forms?

Write the agreed plan back to the user as a short bullet list before continuing.

## Phase 2: Gherkin (QA-BDD role)
- Follow `.agent/skills/cucumber-bdd-generator/SKILL.md`.
- Create `src/test/resources/features/<module>_<capability>.feature` and tag it `@<Module>` plus `@Smoke`/`@Regression`. Add `@wip` while the code is incomplete.
- Show the feature to the user for sign-off.
- Run the dry-run to list the missing steps (the snippets show the required signatures):
  ```bash
  ./mvnw test -Dcucumber.execution.dry-run=true -Dcucumber.filter.tags="@<Module>"
  ```

## Phase 3: Screen intake (SDET-Forms / SDET-Web roles)
- **Forms screens:** follow `.agent/skills/forms-pattern-matcher/SKILL.md` §1–3. Request or capture screenshots, analyse them, agree the crop boxes, run `desktop-helper crop`, and check each anchor with `desktop-helper find`.
- **Web pages (OAF, Fusion, ...):** ask for the page's HTML (Save Page As) or inspect it in a live browser. Prefer stable `id`s; generated ids (OAF `N123`, Fusion/ADF `pt1:_FOr1:...`) are unstable, so use `@id` only when it is meaningful (e.g. `usernameField`). Otherwise use visible link text scoped by its parent (see `OafLoginPage.menuPath`; the Fusion sign-in locators are in `FusionLoginPage`).
- **Android Mobile screens:** inspect the view hierarchy with Appium Inspector or `adb shell uiautomator dump`. Prefer `AppiumBy.accessibilityId(...)` (`content-desc`) or `AppiumBy.id(...)` (`resource-id`) over brittle XPath.

## Phase 4: Implement
| Artifact | Location | Rules |
|----------|----------|-------|
| Forms page | `pages/forms/<Module><Form>Page extends BaseFormsPage` | `super("<module>")`; anchor the window → `setActiveRegion`; keyboard first (`FormsKey`); business-verb methods |
| Web page | `pages/web/<Page> extends BaseWebPage` | Locators as `private static final By`; use `click`/`type`/`typeSecret` from the base class (audited) |
| Mobile page | `pages/mobile/<App><Screen>Page extends BaseMobilePage` | `AppiumBy` locators as `private static final By`; use `tap`/`type`/`typeSecret`/`scrollToText` (audited) |
| Steps | `stepdefs/<Module>Steps` | Constructor-inject `TestContext`; add lazy page getters to `TestContext`; steps only delegate and assert |
| Config | `config.properties` | Any new key gets a default and a README row |
| Mock (optional) | `mock-oaf/*.html` + `@selftest` scenario | Add when new OAF behaviour can be replicated offline (e.g. a new navigator pattern) |

Before moving on, check the code against the rules in `AGENTS.md` §3: no absolute screen coordinates (window-relative `clickRelativeToWindow` only as a last resort), bounded searches, no sleeps, no secrets.

## Phase 5: Self-verify (always; no live application needed)
```bash
./mvnw -q clean test-compile
./mvnw test -Dcucumber.execution.dry-run=true -Dmaven.test.failure.ignore=false -Dcucumber.filter.tags="not @wip"
./mvnw verify -Dcucumber.filter.tags=@selftest -Dbrowser.headless=true
```
All three must pass. When you have desktop access, also check the anchors on the live screen:
```bash
scripts/desktop-helper.sh info
scripts/desktop-helper.sh find src/test/resources/images/forms/<app>/<module>/<anchor>.png
```

## Phase 6: Live run (needs the live application and, for Forms, an interactive desktop)
```bash
./mvnw verify -Dcucumber.filter.tags="@<Module> and not @wip" [-Denv=uat]
```
If it fails:
1. Read the failing step and the exception. The framework errors include fix hints (missing anchor, launcher not found, FRM- dialog text).
2. Open the `before_*` and `FAILURE_*` screenshots for that step (§7).
3. While the screen is still open, use `desktop-helper screenshot` and `find` to see what the framework sees.
4. Fix the root cause (anchor, bounding, keyboard path, locator). Don't fix it by raising timeouts or lowering similarity.
5. Re-run Phases 5 and 6.

## Phase 7: Audit review (mandatory before claiming success)
1. Open `target/cucumber-html-reports/index.html` (zippable together with `target/cucumber-html-reports/images/`), expand a scenario, and click **"Walk through screenshots"** (or any thumbnail) to step through each action's `NNN before ...` screenshot. Use **Business view** to review Gherkin steps and screenshots without technical log clutter.
2. Open `target/audit-screenshots/<run>/<scenario>/` and **look at** the images:
   - Each `before_click_*` shows the right page, with the correct element outlined in red (web) or the expected window active (Forms).
   - Nothing unexpected is on screen: error dialogs, wrong responsibility, stale data.
   - No secrets are visible.
3. Confirm the final screenshot shows the expected business result (e.g. status "Incomplete", a document number).

## Phase 8: Hand-off to the user
Report:
- What was added: feature, page objects, steps, anchors and config keys, with file links.
- The **verification table**: compile ✓/✗, dry-run ✓/✗, @selftest ✓/✗, live run ✓/✗/not possible (and why).
- The report path and audit folder for this run.
- Any open items: anchors still to capture, data assumptions, flaky areas.
- Remove `@wip` only once the live run has passed.
