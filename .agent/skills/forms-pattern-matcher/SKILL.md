---
name: forms-pattern-matcher
description: Capture, name, analyse and match Oracle Forms visual anchors with SikuliX. Use for any Oracle Forms screen work, including asking the user for screenshots, analysing them, cropping anchors, recording manifest metadata, choosing keyboard shortcuts and debugging failed matches.
---

> **ON HOLD:** AGENTS.md currently asks agents to look only for major technical roadblocks. The workflow, rules and checklists in this skill are not in force until AGENTS.md is rebuilt. Apply them only if the user asks.

# Forms Pattern Matcher

Oracle Forms draws itself onto a Java canvas, so there is no DOM to query. The framework finds Forms screens by matching small images ("anchors") with SikuliX, and drives them mainly with the keyboard. This skill explains how to get anchors that match reliably. Forms is only used by applications whose profile (`src/main/resources/apps/<id>.properties`) lists the `forms` tier (today Oracle EBS); anchors live under `images/forms/<app>/`.

## 1. Screenshot intake: ask the user systematically

When you need a Forms screen you haven't seen, **don't guess at its layout.** If you have desktop access, capture the screen yourself (`scripts/desktop-helper.sh screenshot`). Otherwise, ask the user for screenshots with this request, adapting it to the flow:

> To automate **<flow>**, please send full-screen screenshots (PNG, not photos) of:
> 1. The screen **before** the flow starts (e.g. the Navigator with <responsibility> selected).
> 2. **Each window or dialog** that appears, in order, including Find windows, LOVs, Notes and Decisions.
> 3. The **result** screen (e.g. after saving: the "Transaction complete" message in the status bar).
> 4. Any **error** you have seen in this flow (FRM-/APP- dialogs).
>
> Capture them at **100% display scaling** and the **same resolution** the tests will run at. Please also tell me
> your OS, the screen resolution, and which keyboard shortcuts you use in this form (Ctrl+K in Forms lists them).

Save the user's files to `target/agent-screenshots/` (git-ignored). Never commit full screenshots.

## 2. Analyse each screenshot

For every screenshot, write down:
1. **Window title(s)** and which window is active (its title bar is highlighted).
2. **Candidate anchors:** stable, unique visual elements such as window headers, block titles, field prompt labels and icon edges.
3. **Dynamic content to exclude:** dates, user and instance names, record counts, field values, the clock and the cursor.
4. **Keyboard path:** how to reach each field with Tab or Shift+Tab from the first field, and which `FormsKey` saves, queries or closes.
5. **Bounding plan:** which anchor defines the window region, and which sub-regions (`below`, `right`, `grow`) contain the fields.
6. **Crop boxes** as `x,y,w,h` in screenshot pixels, ready for `desktop-helper crop`.

Present this analysis to the user as a short table before writing code.

## 3. Capture anchors

```bash
scripts/desktop-helper.sh info                          # check display.scale.percent=100 and the resolution
scripts/desktop-helper.sh screenshot                    # -> target/agent-screenshots/screen-<ts>.png
scripts/desktop-helper.sh crop --in target/agent-screenshots/screen-<ts>.png \
    --region 412,96,180,22 --name po/po_header_window_anchor \
    --description "Purchase Orders window title text" --theme oracle
scripts/desktop-helper.sh find src/test/resources/images/forms/ebs/po/po_header_window_anchor.png   # expect score >= 0.95
```

### Environment profiles (one anchor set per machine)

Pixels differ per OS, Java runtime (Oracle Java 8 `javaws` vs OpenWebStart/Java 11) and display scale, so anchors are kept per **profile**. `BaseFormsPage` looks for `images/forms/<app>/<profile>/<module>/<name>.png` first and falls back to the generic `images/forms/<app>/<module>/<name>.png`. The profile is `<os>-<java8|openwebstart>-<display scale %>` (e.g. `mac-java8-200`, `windows-java8-100`).

To add a new machine or runtime:
1. Run `scripts/desktop-helper.sh info` and note `anchor.profile=`. Use that name as the folder.
2. Launch Forms the way the tests do (same `forms.launcher.mode`) and bring the window to the front, not covered by Chrome or an IDE. `screenshot` only captures what is on screen.
3. `scripts/desktop-helper.sh screenshot`, then `crop --in <shot> --region x,y,w,h --name <profile>/<module>/<anchor>`. The manifest entry is recorded under the same `<profile>/...` key.
4. `scripts/desktop-helper.sh find src/test/resources/images/forms/<app>/<profile>/<module>/<anchor>.png` with Forms visible; expect score >= 0.95.
5. Re-capture only the anchors that fail on that machine; the rest keep using the generic set.

If an anchor is not found at its captured size, `SikuliManager` retries with resized copies (`forms.anchor.scale.fallback`, `forms.anchor.scales`, minimum similarity `forms.anchor.scale.min.similarity`) and logs `Anchor '<name>' matched at scale x<factor>`. Treat that log line as a signal to capture a proper anchor for the profile, not as a permanent fix.

`crop` writes the PNG to `src/test/resources/images/forms/<app>/<module>/` (or `<profile>/<module>/` when `--name` starts with a profile) and records `similarity`, `resolution`, `scale`, `os`, `captured` and `description` in `images/forms/<app>/manifest.properties`.

### Cropping rules
- Keep crops **small and unique**: 20–120 px tall and wider than tall. Include text or an icon edge, never a flat colour area.
- **Exclude anything dynamic** (see §2). Crop a field's *prompt label*, not the field's value.
- Crop window headers **without** the minimise, maximise and close buttons (they vary by OS theme).
- Check uniqueness. In the source screenshot, `find` should return the intended spot only. If it doesn't, crop more context.
- Naming: `<screen>_<element>_<kind>.png`. Kinds: `window_anchor`, `modal`, `label`, `button`, `icon`, `dialog`.

## 4. Matching rules (enforced by `BaseFormsPage`)

| Rule | How |
|------|-----|
| Default similarity is **0.85** | `forms.default.similarity`; override per image in the manifest (`<img>.similarity=0.9`) |
| Never go below **0.75** | Re-capture instead. A lower threshold causes false positives. |
| Use 0.90–0.95 for small icons and buttons | Small images match by chance more often |
| Bound every search | `waitFor`/`findInActive` search `activeRegion()` only |
| Derive regions from anchors | `regionFromAnchorToScreenEdge(match)`, `match.grow(n)`, `match.below(h)`, `match.right(w)` |
| No absolute screen coordinates | Never `new Region(100, 200, …)` in page code. For a control with no name, anchor or shortcut, use `clickRelativeToWindow(x, y, description)` (position relative to the Forms window, last resort, needs the agent) |

Bounding pattern:
```java
Match header = sikuli.waitAndGetRegion(sikuli.screen(), pattern("po_header_window_anchor.png"), formsTimeout());
setActiveRegion(regionFromAnchorToScreenEdge(header));     // the window
Match supplierLabel = waitFor("po_supplier_label.png");    // bounded to the window
Region supplierField = supplierLabel.right(250);            // derived from the anchor, not absolute
sikuli.typeSafe(supplierField, supplier);
```

## 5. Keyboard first: fallbacks that avoid images

Use `FormsKey` and `sikuli.sendShortcut(...)` (Oracle E-Business Suite default mapping; Ctrl+K in Forms shows your instance's keys):

| Intent | Key | `FormsKey` |
|--------|-----|-----------|
| Next / previous field | Tab / Shift+Tab | `NEXT_FIELD` / `PREVIOUS_FIELD` |
| Next / previous record | ↓ / ↑ | `NEXT_RECORD` / `PREVIOUS_RECORD` |
| Save | Ctrl+S | `SAVE` |
| List of values | Ctrl+L | `LIST_OF_VALUES` |
| Enter query / Execute query | F11 / Ctrl+F11 | `ENTER_QUERY` / `EXECUTE_QUERY` |
| Close window | F4 | `CLOSE_WINDOW` |
| Clear record | F6 | `CLEAR_RECORD` |
| Accept dialog / cancel | Enter / Esc | `ACCEPT` / `CANCEL` |
| Menu | Alt+<letter> | `FILE_MENU` (Alt+F) |

**Menus, tabs and icons (recorded drafts).** Replay order is chosen by OS at run time: key (not on macOS, where F11 / Ctrl+F11 belong to the system), then OCR of the control's text inside the Forms window, then the position recorded relative to the Forms window. All of it needs the Forms agent for the window position. See README "How recorded Forms actions are replayed (by OS)". Prefer an image anchor when a control must be found without OCR. The recorder names unnamed Forms clicks at record time (`ClickNamer`: OCR of the frame taken just before the click, strip around the pointer), so a draft step reading `unnamed control` means OCR read nothing there; check the recording screenshot and re-record with the menu held open briefly.

Preferred field-entry pattern: anchor the window once → click the **first** field's label region → Tab through the fields → `SAVE` → confirm success from a status-bar anchor or OCR. Use images to **confirm state**, and the keyboard to **act**.

## 6. DPI and resolution constraints
- Anchors match only at the scale, resolution and Java runtime they were captured with. `ImageManifest` warns at runtime when the scale differs; use an environment profile (section 3) per machine.
- A macOS Retina display is 200%, so anchors captured there only match on Retina Macs. Capture Windows anchors on the Windows run machine.
- On Apple Silicon, SikuliX matching needs an **x86_64** JDK 17 (Rosetta): extract the Temurin 17 macOS **x64** `.tar.gz` into `~/Library/Java/JavaVirtualMachines/`, check `/usr/libexec/java_home -v 17 -a x86_64`, then `export JAVA_HOME=$(/usr/libexec/java_home -v 17 -a x86_64)` in every terminal that runs Forms tests. `desktop-helper info` must no longer warn about "Intel-only OpenCV". An arm64 JVM makes every anchor search fail even when the window is on screen.
- macOS needs Accessibility and Screen & System Audio Recording permission for the terminal or IDE that runs Maven. Restart it after granting.
- Keep Windows ClearType, the Forms look-and-feel (`oracle` or `generic`) and the colour scheme the same between capture and run. Record the look-and-feel in the manifest with `--theme`.

## 7. Debugging a failed match
1. Open the `before_*` audit screenshot and the `FAILURE desktop` screenshot in the report. Check the red target outline in `before_click_*` — e.g., verify a `Find` button crop didn't match `Clear` or another similarly styled button.
2. **Active vs. inactive title bars:** Oracle Forms changes title-bar color between active (bright/dark blue) and inactive (faded light blue). Always crop window anchors in the state they will be matched (or crop the invariant toolbar/label instead).
3. **OCR (`SikuliManager.readText`):** `SikuliManager` prefers the `tesseract` CLI when available (avoiding Tess4J 4.5.4 / Tesseract 5 library mismatches on macOS). When asserting table rows via OCR, avoid relying on the highlighted/selected first row (white text on dark blue can misread), and click the window header before reading so no background window covers it.
4. Run `scripts/desktop-helper.sh find <anchor> --similarity 0.7` on the live screen and read the `score`.
   - Score 0.75–0.85: rendering drift. Re-capture, or raise the crop's uniqueness.
   - No match: wrong window, wrong scale (`info`), the window is covered, or a security or error dialog is on top.
5. Compare the manifest's `resolution`/`scale`/`os` with `desktop-helper info`. If the Forms window is visible and `find` still returns `found=false`, the anchor was captured from a different Java runtime or display; re-crop it into the current profile (section 3).
5a. **Forms open by hand but the test times out:** check in order: (1) no "Intel-only OpenCV" warning (x86_64 JDK); (2) `find` succeeds with Forms visible; (3) Forms is not behind Chrome (macOS 14+ stops background apps taking focus); (4) Screen Recording and Accessibility are granted.
6. Fix the anchor or the bounding; **never** fix it with longer timeouts or lower similarity alone.

## 8. Checklist before committing anchors
- [ ] Each PNG has a manifest entry with `scale=100` (or a documented exception, e.g. a `mac-java8-200` profile for Retina).
- [ ] Anchors for a new machine or Java runtime live in their own `<profile>/` folder, not overwriting another environment's set.
- [ ] `find` scores ≥ 0.95 on the live screen.
- [ ] No dynamic content, user names or data in any crop.
- [ ] The page object references images only via `pattern("<name>.png")` in its own module folder.
