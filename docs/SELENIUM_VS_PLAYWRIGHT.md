# Selenium vs Playwright for the web tier

Status: **decided and implemented.** The web tier now runs on Playwright (Selenium and the Appium mobile tier were removed). The comparison below is the original evaluation and is kept for reference. See rule 14 in `AGENTS.md` for the conditions that apply once a `web.engine=selenium|playwright` switch exists.

## 1. Scope

This framework has three tiers:

| Tier | Technology | Affected by this decision? |
|------|-----------|----------------------------|
| Web (OAF, Fusion, login pages) | Selenium today | **Yes**, the only tier in scope |
| Forms (Java Web Start / applets) | SikuliX, `FormsAgentClient` | No. Playwright cannot drive Java windows, so the existing logic stays |
| Mobile | Appium (built on Selenium's client) | No. Selenium stays on the classpath regardless |

The only contract between the web and Forms tiers is the JNLP handoff: a downloaded `.jnlp` file in `downloads.dir`, or a `jnlps://` protocol launch. Whichever engine drives the browser must keep honouring that contract.

## 2. Summary

| | Selenium (current) | Playwright (candidate) |
|---|---|---|
| Fit for this project | Working, proven against EBS | Good for OAF/Fusion pages, unproven for the JNLP handoff |
| Biggest advantage | Already built and stable here; shared with Appium | Auto-waiting and fewer flaky waits; built-in tracing |
| Biggest risk | Hand-written wait and download workarounds | Migration effort; `jnlps://` launch; tracing could capture secrets |
| Recommendation | Keep as default | Add as an optional engine behind `web.engine`, after the checks in section 7 |

## 3. Feature comparison

| Area | Selenium 4 | Playwright for Java | Impact here |
|------|-----------|---------------------|-------------|
| Waiting | Explicit: `WebDriverWait`, `ExpectedConditions`. The caller must wait for each condition | Auto-wait on every action (visible, enabled, stable); `setDefaultTimeout` | Less wait code in `BaseWebPage`. Auto-wait counts as a bounded wait under rule 6. `page.waitForTimeout` is forbidden (it is a sleep) |
| Locators | `By`, `WebElement`. Elements can go stale (`StaleElementReferenceException`) | `Locator` is lazy and re-resolved on each action, so no stale elements | Removes the stale-retry loop in `BaseWebPage.click` |
| Browsers | Chrome, Edge, Firefox, Safari through drivers | Chromium, Firefox and WebKit; real Chrome/Edge through `setChannel` | EBS needs real Chrome for `jnlps://` |
| Downloads | Browser prefs plus watching the folder (`DriverManager` does this today, with Safe Browsing workarounds) | `page.waitForDownload` and `Download.saveAs` | Likely simpler for `.jnlp` files; verify against the real instance |
| Protocol launch (`jnlps://`) | Works with real Chrome and the OS handler registered | Same, but only with `channel=chrome`. Bundled Chromium cannot launch OS handlers | Must be proven live before calling the engine supported |
| Reuse or attach to an open browser | Supported (attach and reuse exist in `DriverManager`) | `connectOverCDP` is possible but behaves differently; contexts replace drivers | Needs parity work or a documented gap |
| Diagnostics | Screenshots; logs | Trace viewer (DOM snapshots, network, actions), video, HAR | Useful for debugging, but a secrets risk (section 5) |
| Screenshots with masking | Manual JS highlight, then screenshot | `page.screenshot` with a `mask` option | Helpful for password fields in audit evidence |
| iframes and shadow DOM | `switchTo().frame(...)` is manual | Frame locators and automatic shadow piercing | OAF and Fusion use frames heavily, so this is a real gain |
| Multiple windows | Window handle switching (`selectInstanceWindow`) | `context.pages()`, `waitForPage` | Simpler |
| Parallelism | Possible but disabled (rule 9) | Possible but disabled (rule 9) | No difference. Forms needs the single desktop |
| Mobile | Appium builds on it | No Appium integration | Selenium must stay for the Mobile tier |
| Dependencies | `selenium-java` (already present) | `com.microsoft.playwright:playwright` (new) | Review `./mvnw dependency:tree`. Check Jackson, Gson and SLF4J conflicts with SikuliX and Appium |
| Browser installation | Needs a driver (Selenium Manager) | Downloads its own browsers on first run, which can be blocked on locked-down networks | Use installed Chrome there (`PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD`, `PLAYWRIGHT_DOWNLOAD_HOST`) |
| Licence | Apache-2.0 | Apache-2.0; the downloaded browsers have their own licences | Check with the project owner |
| Maturity | Industry standard, huge ecosystem | Newer, fast-moving, strong Java support | Both are fine |
| Team knowledge | Already in use | New skill to learn | Training cost |

## 4. Pros and cons for this project

### Selenium

Pros:
- Already implemented and passing, with the JNLP handling proven against EBS.
- Needed anyway for Appium, so it is never removed.
- Recorder (`OafRecorder`, `RecordSession`) and generated drafts already target it.

Cons:
- More hand-written waiting and retry code.
- Download and protocol workarounds live in `DriverManager` and depend on Chrome preferences that can change between Chrome versions.
- No built-in tracing.

### Playwright

Pros:
- Auto-wait removes most of the flakiness-handling code.
- Frame and shadow DOM handling suits OAF and Fusion pages.
- Trace viewer makes failure analysis easier.
- Cleaner download API.

Cons:
- A second web engine to maintain next to Selenium, not a replacement.
- Page objects currently use `By` and `WebElement`, so they need a neutral locator layer (touching every page object in `pages/web/`).
- The recorder and the code generator emit Selenium code and would need a Playwright backend, or stay Selenium-only.
- Tracing, video and HAR can capture credentials if left on (section 5).
- Browser download can be blocked in some networks.

## 5. Security and compliance

These are the non-negotiable rules from `AGENTS.md` that apply if Playwright is added:

| Concern | Required control |
|---------|------------------|
| Tracing, video, HAR | **Off by default** (`playwright.trace`, `playwright.video` = `off`) |
| Secrets in traces | No tracing, video or screenshots while `typeSecret` runs. Mask password fields. No DOM snapshots that contain the value |
| Secret handling | Use `Locator.fill` only from `typeSecret`. Never log the value or pass it to `page.evaluate`. Do not enable `DEBUG=pw:api` logging, which prints action arguments |
| Evidence | Trace zips, videos and HARs are git-ignored derived data under `target/`. The report must say when they were captured |
| Audit hooks (rule 11) | Every click and type calls `AuditScreenshotManager.before*Action`. Trace and video add to the audit trail; they never replace it |
| Verification | Inspect a real trace for the credential value before approving the feature |

## 6. Effort estimate by area

| Area | Work | Size |
|------|------|------|
| Neutral `WebSession` and locator layer in `core/web` | New abstraction; move Selenium code behind it with no behaviour change | Medium |
| Port `pages/web` page objects to the neutral API | Mechanical but touches every page object | Medium |
| `PlaywrightWebSession` (waits, downloads, audit hooks, highlight and mask) | New code | Medium |
| `AuditScreenshotManager` | Take a screenshot supplier instead of `TakesScreenshot` | Small |
| `PackageBoundaryTest` | Forbid `com.microsoft.playwright` in `pages/forms`, `core/forms`, `pages/mobile` and `core/mobile`. Fix the known gap with fully qualified references | Small |
| Recorder and generator | Port, or defer and keep Selenium-only | Large (optional) |
| Docs and config | README rows for each new key (`web.engine`, `playwright.channel`, `playwright.trace`, `playwright.video`) | Small |

## 7. Decision criteria

Playwright can be called supported only when all of these are true:

1. `./mvnw dependency:tree` is reviewed and has no conflicts with SikuliX or Appium.
2. `@selftest` against the offline mock passes on both engines in headless mode.
3. A live OAF-to-Forms run works with Playwright, using real Chrome: login, JNLP or `jnlps://` launch, Java security dialog, Forms anchor match, report.
4. A real trace has been searched for the credential value, with none found.
5. Audit screenshots from a Playwright run were viewed and show the outlined target.
6. The boundary tests are extended and passing.
7. `AGENTS.md` and the README are updated to say the engine is available.

## 8. Recommendation

1. Keep Selenium as the default engine.
2. Add Playwright as an optional engine behind `web.engine`, in phases: neutral layer first, with Selenium behaviour unchanged, then the Playwright implementation.
3. Defer the recorder port until the page-object layer is stable.
4. Do not retire Selenium: Appium depends on it, and it is the proven path for the live JNLP handoff.

## 9. Open questions

- Can Playwright's download API replace the current JNLP folder watching, or are the Chrome-pref workarounds still needed? This needs a test on the real EBS instance.
- Is installed Chrome acceptable on all target machines, or must the bundled Chromium work?
- Is the recorder required on Playwright in the first release?
- Is a live EBS instance reachable for the verification in section 7?
