package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.config.AppProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generates a draft feature, page objects and step definitions from a recording.
 *
 * <p>Output respects AGENTS.md: locators and Forms mechanics live only in the page objects, step definitions
 * delegate to them, secrets are never written (steps read them from configuration and use {@code typeSecret}).
 * Drafts are tagged {@code @recorded @wip}, so the dry-run gate ignores them until QA-BDD reviews the wording.
 */
public final class RecordingGenerator {

    private static final String FEATURE_DIR = "src/test/resources/features/";
    private static final String WEB_DIR = "src/main/java/com/centroid/testautomation/pages/web/";
    private static final String FORMS_DIR = "src/main/java/com/centroid/testautomation/pages/forms/";

    private RecordingGenerator() {
    }

    public static GeneratedFiles generate(Recording recording) {
        return generate(recording, RecordingRequires.load(RecordSession.folderFor(recording.name())));
    }

    /** @param requires recordings replayed first (the setup of this flow); each becomes one step before the recorded ones */
    public static GeneratedFiles generate(Recording recording, List<String> requires) {
        String slug = NameUtil.slug(recording.name());
        String cls = NameUtil.className(slug);
        List<Action> actions = menuShortcuts(collapseLauncher(RecordingAnalyzer.analyze(recording.events())));
        boolean hasWeb = actions.stream().anyMatch(a -> !a.isForms() && a.type() != Action.Type.LOGIN
                && a.type() != Action.Type.LOGIC);
        boolean hasForms = actions.stream().anyMatch(Action::isForms);

        Map<String, String> files = new LinkedHashMap<>();
        files.put(FEATURE_DIR + "recorded_" + slug + ".feature", feature(recording.name(), slug, actions, hasForms, requires));
        if (hasWeb) {
            files.put(WEB_DIR + cls + "WebPage.java", webPage(slug, cls, actions));
        }
        if (hasForms) {
            files.put(FORMS_DIR + cls + "FormsPage.java", formsPage(slug, cls));
        }
        return new GeneratedFiles(slug, files);
    }

    // ---------------------------------------------------------------- feature

    /**
     * Java Web Start / OpenWebStart prompts ("Do you want to run this application?", certificate warnings) appear
     * before the Forms client exists and have no Forms window title. They are replaced, together with the launch
     * itself, by one OPEN_FORMS action: the replay waits for the Forms window and accepts those prompts through
     * the handler the hand-written tests use, instead of searching for the prompt's buttons through the Forms agent.
     */
    static List<Action> collapseLauncher(List<Action> actions) {
        int first = -1;
        for (int i = 0; i < actions.size(); i++) {
            if (actions.get(i).isForms()) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return actions;
        }
        int end = first;
        while (end < actions.size() && actions.get(end).isForms() && actions.get(end).type() != Action.Type.UNMATCHED
                && (isLauncherWindow(actions.get(end).window()) || isJavaPromptClick(actions.get(end)))) {
            end++;
        }
        List<Action> out = new ArrayList<>(actions.subList(0, first));
        out.add(new Action(Action.Type.OPEN_FORMS, RecordedEvent.FORMS, "", "", "", "", false));
        out.addAll(actions.subList(end, actions.size()));
        return out;
    }

    /** The Java security dialog's "Continue" is sometimes reported under the applet's main frame title. */
    private static boolean isJavaPromptClick(Action a) {
        return a.type() == Action.Type.SELECT && "Forms main frame".equals(a.window()) && "Continue".equals(a.label());
    }

    /** Blank titles and Java launcher / security prompt titles are not Forms windows. */
    public static boolean isLauncherWindow(String window) {
        if (window == null || window.isBlank()) {
            return true;
        }
        String w = window.toLowerCase(java.util.Locale.ROOT);
        return w.contains("security") || w.contains("warning") || w.contains("openwebstart")
                || w.contains("java") || w.contains("run this application") || w.contains("certificate");
    }


    /**
     * The steps of a setup feature, copied into the generated one (Cucumber cannot run a feature from a step), with
     * the flow switched to the setup's page objects and back.
     */
    static String setupSteps(Path features, String entry, String slug) {
        String content = FeatureSetup.content(features, entry);
        StringBuilder s = new StringBuilder();
        String flow = FeatureSetup.flow(content);
        if (!flow.isEmpty()) {
            s.append("    Given the steps of flow ").append(NameUtil.gherkin(flow)).append(" follow\n");
        }
        FeatureSetup.steps(content).forEach(step -> s.append("    ").append(step).append("\n"));
        return s.append("    And the steps of flow ").append(NameUtil.gherkin(slug)).append(" follow\n").toString();
    }

    static String feature(String title, String slug, List<Action> actions, boolean hasForms) {
        return feature(title, slug, actions, hasForms, List.of());
    }

    static String feature(String title, String slug, List<Action> actions, boolean hasForms, List<String> requires) {
        StringBuilder f = new StringBuilder();
        f.append("@recorded @wip ").append(AppProfile.current().tag()).append(" @flow:").append(slug).append("\n");
        f.append("Feature: ").append(title.replace('\n', ' ')).append("\n");
        f.append("  DRAFT generated from a recording. Review the wording, replace mechanical steps by business steps\n");
        f.append("  where you can, then remove @wip. Secrets are read from configuration, never from this file.\n\n");
        f.append("  Scenario: ").append(title.replace('\n', ' ')).append("\n");
        String keyword = "Given";
        for (String setup : requires) {
            if (FeatureSetup.isFeature(setup)) {
                f.append(setupSteps(Path.of("src/test/resources/features"), setup, slug));
                keyword = "And";
                continue;
            }
            f.append("    ").append(keyword).append(" the recorded flow ").append(NameUtil.gherkin(setup)).append(" has been replayed\n");
            keyword = "And";
        }
        boolean loggedIn = actions.stream().anyMatch(a -> a.type() == Action.Type.LOGIN);
        if (loggedIn) {
            String app = AppProfile.current().displayName();
            f.append("    Given the user navigates to the ").append(app).append(" login page\n");
            f.append("    When the user logs in with valid credentials\n");
            f.append("    Then the ").append(app).append(" Home Page should be displayed\n");
            keyword = "When";
        }
        boolean formsAnnounced = false;
        for (Action a : actions) {
            if (a.type() == Action.Type.LOGIN) {
                continue;
            }
            if (a.isForms() && !formsAnnounced && hasForms) {
                f.append("    # TODO: the Forms window was opened from the web page. Optionally replace the web clicks above by:\n");
                f.append("    #   When the user selects the responsibility \"<responsibility>\"\n");
                f.append("    #   And launches the \"<menu > function>\" form\n");
                f.append("    #   Then the Oracle Forms Navigator window should be active\n");
                formsAnnounced = true;
            }
            if (a.type() == Action.Type.UNMATCHED && position(a) == null) {
                f.append("    # TODO: not replayed - a Forms click the recorder could not name (").append(a.locator().replace('\n', ' '))
                        .append(") in '").append(a.window().replace('\n', ' ')).append("'. Add a step for it, or a keyboard shortcut.\n");
                continue;
            }
            f.append("    ").append(keyword).append(' ').append(step(a, slug)).append('\n');
            keyword = "And";
        }
        return f.toString();
    }

    /** Menu paths and their keys come from {@code forms.menu.shortcuts.default} and {@code forms.menu.shortcuts} (path=key;path=key). */

    /**
     * Keyboard first: a run of menu clicks whose path is a known menu command (for example
     * View, Query By Example, Run) becomes the key press (Ctrl+F11), so replay does not depend on where a menu opens.
     * The longest known path ending at each click wins; clicks it consumes are removed.
     */
    static List<Action> menuShortcuts(List<Action> actions) {
        Map<String, String> keys = new java.util.HashMap<>();
        var cfg = com.centroid.testautomation.core.config.ConfigManager.getInstance();
        // forms.menu.shortcuts.default holds the standard Oracle paths; forms.menu.shortcuts adds or overrides
        String extra = cfg.get("forms.menu.shortcuts.default", "") + ";" + cfg.get("forms.menu.shortcuts", "");
        for (String pair : extra.split(";")) {
            int eq = pair.lastIndexOf('=');
            if (eq > 0) {
                keys.put(menuPath(java.util.Arrays.asList(pair.substring(0, eq).split(">"))), pair.substring(eq + 1).trim());
            }
        }
        List<Action> out = new ArrayList<>();
        for (Action a : actions) {
            Action prev = out.isEmpty() ? null : out.get(out.size() - 1);
            if (prev != null && prev.type() == Action.Type.UNMATCHED && a.type() == Action.Type.UNMATCHED
                    && java.util.Objects.equals(a.window(), prev.window())) {
                // the same menu level is recorded twice (the press, then the hover trail), and a menu pick is
                // followed by an unnamed click on the same spot: keep one entry per level.
                // Two real presses on exactly the same spot are not a menu recorded twice: a poplist or list of
                // values is opened by the first and an item is picked by the second. A menu's press and hover trail
                // are the same level, and they differ in position (item centre against the pointer).
                if (!a.label().isBlank() && menuPath(List.of(a.label())).equals(menuPath(List.of(prev.label())))
                        && (isHover(a) || isHover(prev) || !java.util.Arrays.equals(position(a), position(prev)))) {
                    out.set(out.size() - 1, a);
                    continue;
                }
                if (a.label().isBlank() && !prev.label().isBlank()
                        && java.util.Arrays.equals(position(a), position(prev))) {
                    continue;
                }
            }
            if (prev != null && prev.type() == Action.Type.MENU && a.type() == Action.Type.UNMATCHED
                    && a.label().isBlank() && position(a) != null) {
                String[] pos = prev.locator().split(";");
                if (pos[pos.length - 1].equals(position(a)[0] + "," + position(a)[1])) {
                    continue; // the release/second click on the menu item just picked
                }
            }
            if (a.type() == Action.Type.UNMATCHED && !a.label().isBlank()) {
                for (int len = Math.min(4, out.size() + 1); len >= 1; len--) {
                    List<String> path = new ArrayList<>();
                    boolean chain = true;
                    for (int k = out.size() - (len - 1); k < out.size(); k++) {
                        Action p = out.get(k);
                        chain &= p.type() == Action.Type.UNMATCHED && !p.label().isBlank();
                        path.add(p.label());
                    }
                    path.add(a.label());
                    String key = chain ? keys.get(menuPath(path)) : null;
                    if (key != null) {
                        // keep the menu clicks too: replay picks the key or the clicks by OS (Platform.functionKeys)
                        List<Action> parts = new ArrayList<>(out.subList(out.size() - (len - 1), out.size()));
                        parts.add(a);
                        List<String> pos = new ArrayList<>();
                        for (Action p : parts) {
                            int[] xy = position(p);
                            if (xy == null) {
                                pos.clear();
                                break;
                            }
                            pos.add(xy[0] + "," + xy[1]);
                        }
                        for (int k = 1; k < len; k++) {
                            out.remove(out.size() - 1);
                        }
                        out.add(new Action(Action.Type.MENU, a.source(), a.window(),
                                parts.stream().map(Action::label).collect(java.util.stream.Collectors.joining(" > ")),
                                key, String.join(";", pos), false));
                        a = null;
                        break;
                    }
                }
                if (a == null) {
                    continue;
                }
            }
            out.add(a);
        }
        return out;
    }

    private static boolean isHover(Action a) {
        return a.locator().contains("via:hover");
    }

    private static String menuPath(List<String> labels) {
        return labels.stream().map(l -> l.replace("&", "").replace("...", "").replace("\u2026", "").trim()
                .toLowerCase(java.util.Locale.ROOT)).collect(java.util.stream.Collectors.joining(">"));
    }

    /** Window-relative click position from the recorded locator ({@code class:..;x:..;y:..}), or null when unknown. */
    static int[] position(Action a) {
        Map<String, String> h = hints(a.locator());
        try {
            return h.containsKey("x") && h.containsKey("y")
                    ? new int[] {Integer.parseInt(h.get("x").trim()), Integer.parseInt(h.get("y").trim())} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A Forms label without the tooltip, "List Values" and "ALT x" noise the agent adds; replay matches either form. */
    private static Action tidy(Action a) {
        if (!a.isForms() || a.label() == null || a.label().isBlank() || a.type() == Action.Type.SCROLL
                || a.type() == Action.Type.POINTER || a.type() == Action.Type.MENU || a.type() == Action.Type.LOGIC
                || a.type() == Action.Type.GRID) {
            return a;
        }
        String clean = com.centroid.testautomation.core.forms.FormsSnapshot.baseLabel(a.label());
        return clean.isBlank() || clean.equals(a.label()) ? a
                : new Action(a.type(), a.source(), a.window(), clean, a.value(), a.locator(), a.secret());
    }

    static String step(Action raw, String slug) {
        Action a = tidy(raw);
        String forms = a.isForms() ? "in Forms " : "";
        return switch (a.type()) {
            case SELECT -> a.isForms()
                    ? forms + "the user selects " + NameUtil.gherkin(a.label()) + " in " + NameUtil.gherkin(a.window())
                    : "the user selects " + NameUtil.gherkin(a.label());
            case ENTER -> a.secret()
                    ? forms + "the user enters the secret " + NameUtil.gherkin(secretKey(slug, a.label())) + " in the "
                            + NameUtil.gherkin(a.label()) + " field" + (a.isForms() ? " of " + NameUtil.gherkin(a.window()) : "")
                    : forms + "the user enters " + NameUtil.gherkin(a.value()) + " in the " + NameUtil.gherkin(a.label())
                            + " field" + (a.isForms() ? " of " + NameUtil.gherkin(a.window()) : "");
            case CHOOSE -> a.isForms()
                    ? "in Forms the user chooses " + NameUtil.gherkin(a.value()) + " in the " + NameUtil.gherkin(a.label())
                            + " list of " + NameUtil.gherkin(a.window())
                    : "the user chooses " + NameUtil.gherkin(a.value()) + " in the " + NameUtil.gherkin(a.label()) + " field";
            case TOOL -> "in Forms the user presses the toolbar button " + NameUtil.gherkin(a.label());
            case ENTRY -> "in Forms the user opens the list entry " + NameUtil.gherkin(a.label());
            case TREE -> "in Forms the user " + a.value() + "s the tree entry " + NameUtil.gherkin(a.label());
            case CELL -> cellStep(a);
            case PRESS -> RecordingAnalyzer.CLEAR_FIELD_LABEL.equals(a.label())
                    ? "in Forms the user clears the field"
                    : "in Forms the user presses " + NameUtil.gherkin(keyWording(a.value()));
            case OPEN_FORMS -> "the Oracle Forms window should be open";
            case LOGIC -> a.value();
            case GRID -> switch (a.label()) {
                case GridSteps.ALL -> "in Forms the user selects all lines of " + NameUtil.gherkin(a.window());
                case GridSteps.TICK -> "in Forms the user ticks line " + a.value() + " of " + NameUtil.gherkin(a.window());
                case GridSteps.UNTICK -> "in Forms the user unticks line " + a.value() + " of " + NameUtil.gherkin(a.window());
                case GridSteps.NEW -> "in Forms the user starts a new record from the " + NameUtil.gherkin(a.value())
                        + " field of " + NameUtil.gherkin(a.window());
                default -> "in Forms the user has entered the last line";
            };
            case CAPTURE -> (a.isForms() ? "in Forms " : "") + "the user captures the "
                    + (a.label().isBlank() ? "focused" : NameUtil.gherkin(a.label())) + " field"
                    + (a.isForms() ? " of " + NameUtil.gherkin(a.window()) : "") + " as " + NameUtil.gherkin(a.value());
            case MENU -> "in Forms the user chooses the menu " + NameUtil.gherkin(a.label()) + " at positions "
                    + NameUtil.gherkin(a.locator()) + " with shortcut " + NameUtil.gherkin(a.value());
            case SCROLL -> {
                int[] at = position(a);
                yield "in Forms the user scrolls " + a.label() + " " + a.value() + " at position " + at[0] + "," + at[1] + " of the Forms window";
            }
            case POINTER -> {
                int[] at = position(a);
                String where = " position " + at[0] + "," + at[1];
                yield switch (a.label()) {
                    case "double" -> "in Forms the user double-clicks at" + where + " of the Forms window";
                    case "right" -> "in Forms the user right-clicks at" + where + " of the Forms window";
                    default -> "in Forms the user drags from" + where + " to position " + a.value() + " of the Forms window";
                };
            }
            case UNMATCHED -> {
                int[] at = position(a);
                yield a.label().isBlank()
                        ? "in Forms the user clicks the unnamed control at position " + at[0] + "," + at[1] + " of the Forms window"
                        : "in Forms the user clicks " + NameUtil.gherkin(a.label()) + " at position " + at[0] + "," + at[1] + " of the Forms window";
            }
            case LOGIN -> throw new IllegalStateException("LOGIN is handled by the caller");
        };
    }

    /** The Oracle function name for a recorded key ({@code Ctrl+Down} is "Insert Record"), else the key as recorded. */
    private static String keyWording(String recorded) {
        return com.centroid.testautomation.core.forms.FormsKey.pressed(recorded)
                .flatMap(com.centroid.testautomation.core.forms.FormsKey::function)
                .orElse(recorded);
    }

    /** Configuration key a person fills in with the real secret. */
    public static String secretKey(String slug, String label) {
        return "recorded." + slug + "." + NameUtil.slug(label);
    }

    // ---------------------------------------------------------------- web page

    static String webPage(String slug, String cls, List<Action> actions) {
        Map<String, List<String>> clicks = new LinkedHashMap<>();
        Map<String, List<String>> fields = new LinkedHashMap<>();
        for (Action a : actions) {
            if (a.type() == Action.Type.CAPTURE && !a.isForms() && !a.label().isBlank() && !a.locator().isBlank()) {
                fields.putIfAbsent(a.label(), fieldLocators(a));
                continue;
            }
            if (a.isForms() || a.type() == Action.Type.LOGIN || a.type() == Action.Type.PRESS
                    || a.type() == Action.Type.CAPTURE || a.type() == Action.Type.LOGIC) {
                continue;
            }
            if (a.type() == Action.Type.SELECT) {
                clicks.putIfAbsent(a.label(), clickLocators(a));
            } else {
                fields.putIfAbsent(a.label(), fieldLocators(a));
            }
        }
        StringBuilder s = new StringBuilder();
        s.append("package com.centroid.testautomation.pages.web;\n\n");
        s.append("import com.centroid.testautomation.core.web.BaseWebPage;\n\n");
        s.append("import java.util.List;\nimport java.util.Map;\n\n");
                s.append("/** DRAFT generated from the '").append(slug).append("' recording. Review the locators before relying on them. */\n");
        s.append("public class ").append(cls).append("WebPage extends BaseWebPage implements RecordedWebFlow {\n\n");
        s.append("    private static final Map<String, List<String>> CLICKS = ").append(table(clicks)).append(";\n");
        s.append("    private static final Map<String, List<String>> FIELDS = ").append(table(fields)).append(";\n\n");
        s.append("    public void select(String label) {\n        if (selectTreeIfPath(label)) {\n            return; // a menu-tree path: folders are expanded only when closed\n        }\n        click(locate(CLICKS, label), label);\n    }\n\n");
        s.append("    public void enter(String label, String value) {\n        type(locate(FIELDS, label), value, label);\n    }\n\n");
        s.append("    public void enterSecret(String label, String secret) {\n        typeSecret(locate(FIELDS, label), secret, label);\n    }\n\n");
        s.append("    /** Reads the field (the focused one when the label is blank) and keeps it for the report and later steps. */\n");
        s.append("    @Override\n    public void capture(String label, String name) {\n");
        s.append("        capture(FIELDS.getOrDefault(label, List.of()), label, name);\n    }\n\n");
        s.append("    public void choose(String label, String visibleText) {\n");
        s.append("        choose(locate(FIELDS, label), visibleText, label);\n    }\n\n");
        s.append("    /** First recorded locator that is visible; when none is, the run stops with a no-valid-responsibility message. */\n");
        s.append("    private String locate(Map<String, List<String>> table, String label) {\n");
        s.append("        List<String> candidates = table.get(label);\n");
        s.append("        if (candidates == null) {\n");
        s.append("            throw new IllegalArgumentException(\"No recorded target named '\" + label + \"'\");\n        }\n");
        s.append("        return firstVisibleOrFail(candidates, label);\n    }\n}\n");
        return s.toString();
    }

    private static String table(Map<String, List<String>> map) {
        if (map.isEmpty()) {
            return "Map.of()";
        }
        StringBuilder t = new StringBuilder("Map.ofEntries(\n");
        List<String> entries = new ArrayList<>();
        map.forEach((label, by) -> entries.add("            Map.entry(" + NameUtil.javaString(label) + ", List.of("
                + by.stream().map(NameUtil::javaString).collect(java.util.stream.Collectors.joining(", ")) + "))"));
        return t.append(String.join(",\n", entries)).append(")").toString();
    }

    /** Most stable first: visible text, then id and name (OAF ids can be regenerated, so they come last). */
    static List<String> clickLocators(Action a) {
        Map<String, String> hints = hints(a.locator());
        List<String> by = new ArrayList<>();
        if (hints.containsKey("link")) {
            by.add(xpathSelector("//a[normalize-space(.)=" + xpathLiteral(hints.get("link")) + "]"));
        }
        String text = hints.getOrDefault("text", a.label());
        if (!text.isBlank()) {
            String q = xpathLiteral(text);
            by.add(xpathSelector("//*[self::a or self::button or self::input or self::img or self::span]"
                    + "[normalize-space(.)=" + q + " or @value=" + q + " or @title=" + q + " or @alt=" + q + "]"));
        }
        addIdName(by, hints);
        return by;
    }

    static List<String> fieldLocators(Action a) {
        Map<String, String> hints = hints(a.locator());
        List<String> by = new ArrayList<>();
        if (hints.containsKey("name")) {
            by.add(attributeSelector("name", hints.get("name")));
        }
        if (hints.containsKey("id")) {
            by.add(attributeSelector("id", hints.get("id")));
        }
        if (!a.label().isBlank()) {
            String q = xpathLiteral(a.label());
            by.add(xpathSelector("//label[normalize-space(.)=" + q + "]/following::*[self::input or self::select or self::textarea][1]"));
        }
        return by;
    }

    private static void addIdName(List<String> by, Map<String, String> hints) {
        if (hints.containsKey("id")) {
            by.add(attributeSelector("id", hints.get("id")));
        }
        if (hints.containsKey("name")) {
            by.add(attributeSelector("name", hints.get("name")));
        }
    }

    /** A raw Playwright XPath selector, used as is by replay. {@code table} quotes it for generated Java. */
    private static String xpathSelector(String xpath) {
        return "xpath=" + xpath;
    }

    /** Matches by attribute through XPath, so ids such as {@code N27:Go} or {@code a|input} need no CSS escaping. */
    private static String attributeSelector(String attribute, String value) {
        return xpathSelector("//*[@" + attribute + "=" + xpathLiteral(value) + "]");
    }

    /** Parses {@code id:x;name:y;link:z} hints. A value may contain ':' but not ';' (the recorder removes those). */
    static Map<String, String> hints(String locator) {
        Map<String, String> out = new LinkedHashMap<>();
        if (locator == null || locator.isBlank()) {
            return out;
        }
        for (String part : locator.split(";")) {
            int colon = part.indexOf(':');
            if (colon > 0 && colon < part.length() - 1) {
                out.putIfAbsent(part.substring(0, colon).trim(), part.substring(colon + 1).trim());
            }
        }
        return out;
    }

    /** XPath string literal that survives quotes in the text. */
    static String xpathLiteral(String s) {
        if (!s.contains("'")) {
            return "'" + s + "'";
        }
        if (!s.contains("\"")) {
            return "\"" + s + "\"";
        }
        return "concat('" + s.replace("'", "', \"'\", '") + "')";
    }

    // ---------------------------------------------------------------- forms page

    static String formsPage(String slug, String cls) {
        return """
                package com.centroid.testautomation.pages.forms;

                import com.centroid.testautomation.core.forms.BaseFormsPage;
                import com.centroid.testautomation.core.forms.FormsAgentClient;
                import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
                import com.centroid.testautomation.core.forms.KeyNames;
                import com.centroid.testautomation.core.forms.ReplayCapabilities;
                import com.centroid.testautomation.core.report.AuditScreenshotManager;
                import com.centroid.testautomation.core.report.SecretMasker;
                import com.centroid.testautomation.core.Waits;
                import com.centroid.testautomation.core.config.ConfigManager;
                import com.centroid.testautomation.core.config.Platform;
                import com.centroid.testautomation.pages.forms.ebs.FormsNavigatorPage;

                import java.time.Duration;

                /**
                 * DRAFT generated from the '%s' recording. Works through the Forms agent (focus) and real key events;
                 * it needs forms.agent.enabled=true. Review before relying on it.
                 */
                public class %sFormsPage extends BaseFormsPage implements RecordedFormsFlow {

                    public %sFormsPage() {
                        super("recorded");
                    }

                    /** Waits for the Forms window; Java Web Start / security prompts on the way are accepted. */
                    public void awaitLaunch() {
                        new FormsNavigatorPage().waitForFormsLaunch(ConfigManager.getInstance().getInt("forms.timeout.seconds", 45));
                    }

                    public void select(String window, String label) {
                        if (clickButton(label)) {
                            return;
                        }
                        focus(window, label);
                        press("Space");
                    }

                    public void enter(String window, String label, String value) {
                        focus(window, label);
                        typeValue(window, label, value);
                    }

                    public void enterSecret(String window, String label, String secret) {
                        focus(window, label);
                        SecretMasker.register(secret);
                        try (AuditScreenshotManager.Suppression ignored = AuditScreenshotManager.suppress()) {
                            oculix.typeIntoFocused(secret);
                        }
                    }

                    /**
                     * Keyboard first where the OS lets Forms receive the key (Platform.functionKeys: off on macOS),
                     * otherwise the recorded menu clicks, each relative to the Forms window.
                     */
                    public void chooseMenu(String path, String positions, String key) {
                        ReplayCapabilities.logOnce();
                        if (ReplayCapabilities.menuRoute(ReplayCapabilities.functionKeys(), !key.isBlank()) == ReplayCapabilities.MenuRoute.KEY) {
                            log.info("Menu '{}': using key {} ({})", path, key, Platform.os());
                            press(key);
                            return;
                        }
                        if (positions.isBlank()) {
                            throw new FormsElementNotFoundException("Menu '" + path + "' cannot use " + key + " on "
                                    + Platform.os() + " and no click positions were recorded. Re-record it.");
                        }
                        log.info("Menu '{}': replaying the recorded menu clicks ({}; the key {} is not used here)", path, Platform.os(), key);
                        String[] names = path.split(" > ");
                        String[] at = positions.split(";");
                        for (int i = 0; i < at.length; i++) {
                            String[] xy = at[i].split(",");
                            clickByTextOrPosition(i < names.length ? names[i] : "", Integer.parseInt(xy[0].trim()),
                                    Integer.parseInt(xy[1].trim()));
                            Waits.pause(Duration.ofMillis(400));
                        }
                    }

                    public void clickAtPosition(int x, int y) {
                        clickRelativeToWindow(x, y, "unnamed Forms control");
                    }

                    public void clickAtPosition(String label, int x, int y) {
                        clickByTextOrPosition(label, x, y);
                    }

                    public void press(String keyName) {
                        KeyNames.Parsed key = KeyNames.parse(keyName);
                        oculix.sendShortcut(null, key.key(), key.modifier());
                    }

                    private void focus(String window, String label) {
                        if (!FormsAgentClient.getInstance().focusWhenReady(window, label, 0)) {
                            throw new FormsElementNotFoundException("Forms field '" + label + "' in window '" + window
                                    + "' was not found through the Forms agent. Is forms.agent.enabled=true and the window open?");
                        }
                    }
                }
                """.formatted(slug, cls, cls);
    }

    /** A cell named {@code Column = value} is found by what it shows, one named {@code Column # row} by its place. */
    private static String cellStep(Action a) {
        String verb = "in Forms the user " + a.value() + "s ";
        int equals = a.label().indexOf(" = ");
        if (equals > 0) {
            return verb + "the grid row where " + NameUtil.gherkin(a.label().substring(0, equals)) + " is "
                    + NameUtil.gherkin(a.label().substring(equals + 3));
        }
        int hash = a.label().lastIndexOf(" # ");
        return verb + "row " + a.label().substring(hash + 3) + " of the grid column "
                + NameUtil.gherkin(a.label().substring(0, hash));
    }
}
