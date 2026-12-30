import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsRecorder;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.record.Action;
import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.core.record.RecordingAnalyzer;
import com.centroid.testautomation.core.web.OafRecorder;
import com.centroid.testautomation.core.web.PageMessage;
import com.google.gson.*;
import com.microsoft.playwright.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Teach by doing: records what a person does once, in Forms and in the browser that opened it, and drafts skills from
 * it. A skill keeps where the person ended up, so corrections are cleaned away and listed. Nothing here knows any form:
 * names come from the recording. draft() needs neither Forms nor a browser.
 */
final class Demo {

    // ---- recording ----

    private static volatile boolean recording;
    private static Thread thread;
    private static final List<RecordedEvent> EVENTS = Collections.synchronizedList(new ArrayList<>());
    private static final Set<String> TABS = Collections.synchronizedSet(new HashSet<>());
    /** What the field with the cursor showed, by window and label: a value picked from a list is not typed. */
    private static final Map<String, String> SHOWN = Collections.synchronizedMap(new HashMap<>());
    /** What each window showed after it was saved, such as the number it got. */
    private static final Map<String, Map<String, String>> SAVED = Collections.synchronizedMap(new LinkedHashMap<>());
    private static volatile String listening = "";
    /** What Forms or a web page said in a box while recording: when, in which window, after which field, the words. */
    record Said(long ts, String window, String field, String text) {
    }
    private static final List<Said> SAID = Collections.synchronizedList(new ArrayList<>());
    private static final Map<String, String> SHOWING = new HashMap<>(); // where a message is up now, so it counts once
    private static RecordedEvent opener; // the field a list of values was opened from
    private static String before = "";

    static boolean recording() {
        return recording;
    }

    static synchronized String start(int port) throws InterruptedException {
        if (recording) throw new IllegalStateException("A recording is already running.");
        EVENTS.clear();
        TABS.clear();
        SHOWN.clear();
        SAVED.clear();
        SAID.clear();
        SHOWING.clear();
        opener = null;
        listening = "";
        recording = true;
        CountDownLatch ready = new CountDownLatch(1);
        thread = new Thread(() -> record(port, ready), "demo-recorder");
        thread.setDaemon(true);
        thread.start();
        ready.await(30, TimeUnit.SECONDS);
        if (listening.isEmpty()) {
            stop();
            throw new IllegalStateException("Neither Forms nor the browser can be recorded. Open Forms from this page first.");
        }
        return listening;
    }

    static synchronized void stop() throws InterruptedException {
        recording = false;
        if (thread != null) thread.join(15_000);
        thread = null;
    }

    /** One thread does everything: Playwright may only be used from the thread that made it. */
    private static void record(int port, CountDownLatch ready) {
        FormsAgentClient client = FormsAgentClient.getInstance();
        FormsRecorder forms = new FormsRecorder(client);
        Playwright playwright = null;
        BrowserContext context = null;
        Map<Page, OafRecorder> pages = new HashMap<>();
        try {
            try {
                playwright = Playwright.create();
                context = playwright.chromium().connectOverCDP("http://localhost:" + port).contexts().get(0);
                for (Page page : context.pages()) { // what an earlier recording left behind is thrown away
                    OafRecorder web = new OafRecorder(() -> page);
                    web.poll();
                    pages.put(page, web);
                    quietly(page, "() => { document.getElementById('__ebsHide')?.remove(); sessionStorage.removeItem('__ebsstop'); }");
                }
            } catch (PlaywrightException e) {
                context = null;
            }
            boolean formsOn = forms.ensureStarted();
            if (formsOn) forms.drain();
            listening = formsOn && context != null ? "Forms and the browser" : formsOn ? "Forms only" : context != null ? "the browser only" : "";
            ready.countDown();
            boolean last = false;
            while (!listening.isEmpty() && !last) {
                last = !recording; // one more pass after Stop, for what was done just before it
                if (forms.ensureStarted()) readForms(client, forms);
                if (context != null) {
                    try {
                        for (Page page : context.pages()) {
                            OafRecorder web = pages.computeIfAbsent(page, p -> new OafRecorder(() -> p));
                            EVENTS.addAll(web.poll());
                            readPage(page);
                            if (web.stopRequested()) recording = false;
                        }
                    } catch (PlaywrightException e) {
                        // a page is closing; the next pass reads the others
                    }
                }
                if (!last) Thread.sleep(400);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            forms.stop();
            if (context != null)
                for (Page page : context.pages())
                    quietly(page, "() => { const s = document.createElement('style'); s.id = '__ebsHide';"
                            + " s.textContent = '#__ebsStopBtn{display:none!important}'; document.head.appendChild(s); }");
            if (playwright != null) playwright.close(); // lets go of the browser; its tabs stay
            recording = false;
            ready.countDown();
        }
    }

    private static void quietly(Page page, String script) {
        try {
            page.evaluate(script);
        } catch (PlaywrightException e) {
            // the page is loading or gone
        }
    }

    private static void readPage(Page page) {
        try {
            var shown = PageMessage.parse(String.valueOf(page.evaluate("() => document.body ? document.body.innerText : ''")));
            said("page " + page.hashCode(), shown.filter(m -> m.severity().matches("(?i)error|warning"))
                    .map(m -> (m.code() + " " + m.text()).trim()).orElse(null), "");
        } catch (PlaywrightException e) {
            // the page is loading or gone
        }
    }

    /** Keeps a message once for as long as it stays up, with the field worked on before it. */
    private static void said(String where, String text, String window) {
        if (text == null || text.isBlank()) {
            SHOWING.remove(where);
        } else if (!text.equals(SHOWING.put(where, text))) {
            RecordedEvent last = lastField();
            String at = window.isEmpty() ? "" : last == null ? "" : window(last.window());
            SAID.add(new Said(System.currentTimeMillis(), at, window.isEmpty() || last == null ? "" : label(last.label()), text));
        }
    }

    private static RecordedEvent lastField() {
        synchronized (EVENTS) {
            for (int i = EVENTS.size() - 1; i >= 0; i--) {
                RecordedEvent e = EVENTS.get(i);
                if (e.source().equals(RecordedEvent.FORMS) && e.kind().equals("FIELD") && !e.label().isBlank()
                        && !label(e.label()).equalsIgnoreCase("Find")) return e;
            }
        }
        return null;
    }

    private static String text(FormsSnapshot s, RecordedEvent at) {
        FormsSnapshot.Element e = HybridAgent.field(s, label(at.label()), row(at.locator()));
        return e == null || e.text() == null ? "" : e.text().trim();
    }

    /**
     * A value picked from a list of values is never typed. When the list closes, the field it was opened from is read,
     * so that a run can type the value into that field.
     */
    private static void readList(FormsSnapshot s) {
        boolean open = !HybridAgent.listRows(s).isEmpty() || HybridAgent.field(s, "Find", 0) != null;
        if (open && opener == null) {
            RecordedEvent last = lastField();
            if (last == null) return;
            before = text(s, last);
            opener = new RecordedEvent(System.currentTimeMillis(), RecordedEvent.FORMS, "CHANGE", "FIELD", last.window(), last.label(),
                    "", row(last.locator()) > 0 ? "list;row:" + row(last.locator()) : "list");
        } else if (!open && opener != null) {
            String now = text(s, opener);
            if (!now.isEmpty() && !now.equals(before))
                EVENTS.add(new RecordedEvent(opener.ts(), opener.source(), opener.type(), opener.kind(), opener.window(), opener.label(),
                        now, opener.locator()));
            opener = null;
        }
    }

    private static void readForms(FormsAgentClient client, FormsRecorder forms) {
        List<RecordedEvent> got = forms.drain();
        EVENTS.addAll(got);
        for (String line : client.tabs()) {
            String[] c = line.split("\t", -1);
            if (c.length > 2) TABS.add(c[2]);
        }
        forms.focusedField().ifPresent(f -> {
            if (!f.value().isBlank()) SHOWN.put(key(f.window(), f.label()), f.value());
        });
        // After a save the record shows what it was given, its number among it.
        for (RecordedEvent e : got) if (saves(e.type(), e.value())) SAVED.put(window(e.window()), new LinkedHashMap<>());
        client.snapshot().ifPresent(s -> {
            readList(s);
            String listed = HybridAgent.processMessages(s);
            // A list of values is drawn like a box, but says nothing went wrong.
            boolean list = !HybridAgent.listRows(s).isEmpty() || HybridAgent.field(s, "Find", 0) != null;
            said("forms", listed != null ? listed : list ? null : HybridAgent.popup(s), "Forms");
            if (!SAVED.isEmpty()) readSaved(s);
        });
    }

    private static void readSaved(FormsSnapshot s) {
        for (FormsSnapshot.Element e : s.elements()) {
            Map<String, String> values = SAVED.get(window(e.window()));
            if (values != null && e.kind().equals("FIELD") && e.text() != null && !e.text().isBlank())
                values.putIfAbsent(label(e.label()), e.text().trim());
        }
    }

    /** The draft of what was recorded. "join" names the parts (from 2) to keep in one skill with the part before. */
    static JsonObject result(Set<Integer> join) {
        synchronized (EVENTS) {
            return draft(new ArrayList<>(EVENTS), new HashSet<>(TABS), new HashMap<>(SHOWN), new LinkedHashMap<>(SAVED), join,
                    new ArrayList<>(SAID));
        }
    }

    // ---- drafting ----

    static String window(String title) {
        return title.replaceFirst("\\s+-\\s+.*$", "").replaceFirst("\\s*\\([^()]*\\)\\s*$", "").trim();
    }

    static String label(String raw) {
        return HybridAgent.plainLabel(raw).replaceFirst("(?i)\\s*\\bRequired$", "").trim();
    }

    private static String key(String window, String label) {
        return window(window) + "|" + label(label);
    }

    private static boolean saves(String type, String value) {
        return type.equals("KEY") && value.matches("(?i)ctrl\\+s|f10");
    }

    private static String camel(String text) {
        StringBuilder out = new StringBuilder();
        for (String word : text.toLowerCase().split("[^a-z0-9]+"))
            if (!word.isEmpty()) out.append(out.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        return out.isEmpty() ? "field" : out.toString();
    }

    /** Backspace takes back a typed character: without this a corrected word is read as two entries. */
    static List<RecordedEvent> corrected(List<RecordedEvent> events) {
        List<RecordedEvent> out = new ArrayList<>();
        for (RecordedEvent e : events) {
            if (e.type().equals("KEY") && e.value().equals("Backspace")) {
                RecordedEvent before = out.isEmpty() ? null : out.getLast();
                if (before != null && before.type().equals("CHAR") && key(before.window(), before.label()).equals(key(e.window(), e.label()))) {
                    out.removeLast();
                    String rest = before.value().substring(0, Math.max(0, before.value().length() - 1));
                    if (!rest.isEmpty()) out.add(new RecordedEvent(before.ts(), before.source(), "CHAR", before.kind(), before.window(),
                            before.label(), rest, before.locator()));
                }
                continue;
            }
            out.add(e);
        }
        return out;
    }

    private static final class Field {
        String title, tab = "", type = "", value = "", then = "";
        int row; // 0: a field of the record itself
    }

    private static final class Part {
        boolean web, saved, approve, touched;
        String function = "", menu = "", responsibility = "";
        final Map<String, Field> fields = new LinkedHashMap<>(); // "label" or "label#row"
        final List<JsonObject> before = new ArrayList<>(), after = new ArrayList<>(), webSteps = new ArrayList<>();
        final List<String[]> pass = new ArrayList<>(); // from "1.number", to "header.key"
        final List<String> said = new ArrayList<>(); // messages met on the way
        String number = "";

        boolean empty() {
            return fields.isEmpty() && webSteps.isEmpty();
        }
    }

    static JsonObject draft(List<RecordedEvent> raw, Set<String> tabs, Map<String, String> shown,
            Map<String, Map<String, String>> saved, Set<Integer> join) {
        return draft(raw, tabs, shown, saved, join, List.of());
    }

    static JsonObject draft(List<RecordedEvent> raw, Set<String> tabs, Map<String, String> shown,
            Map<String, Map<String, String>> saved, Set<Integer> join, List<Said> messages) {
        List<String> dropped = new ArrayList<>(), questions = new ArrayList<>();
        List<Part> parts = new ArrayList<>();
        Part part = new Part();
        List<String> path = new ArrayList<>(); // the links that led from the home page to here
        String tab = "", button = null; // the last Forms button pressed: web events after it are its page
        Field page = null;
        boolean moved = false, forms = false; // moved: went elsewhere since the save
        int found = 1;

        for (Action a : RecordingAnalyzer.analyze(corrected(raw))) {
            String name = label(a.label());
            if (a.type() == Action.Type.LOGIN) continue;
            if (!a.isForms()) {
                if (a.type() == Action.Type.SELECT && name.contains(" \u203A ")) {
                    path = List.of(name.split(" \u203A "));
                    moved = true;
                    continue;
                }
                if (forms && part.saved && moved && (a.type() == Action.Type.ENTER || a.type() == Action.Type.CHOOSE)) {
                    parts.add(part);
                    part = new Part();
                    forms = false;
                    moved = false;
                    button = null;
                }
                if (forms && button != null) { // the web page a Forms button opened
                    if (page == null) {
                        page = part.fields.computeIfAbsent(button, k -> new Field());
                        page.title = button;
                        page.type = "page";
                        String at = button;
                        part.before.removeIf(s -> at.equals(VisionAgent.str(s, "target")));
                        part.after.removeIf(s -> at.equals(VisionAgent.str(s, "target")));
                    }
                    if (a.type() == Action.Type.SELECT && !name.isEmpty()) {
                        if (!page.then.isEmpty()) page.value = add(page.value, "click " + page.then);
                        page.then = name;
                    } else if ((a.type() == Action.Type.ENTER || a.type() == Action.Type.CHOOSE) && !a.secret()) {
                        page.value = add(page.value, a.value().equals("checked") ? name : a.value().equals("unchecked") ? "-" + name : name + "=" + a.value());
                    }
                    continue;
                }
                if (forms) {
                    if (a.type() == Action.Type.ENTER || a.type() == Action.Type.CHOOSE)
                        dropped.add("\"" + name + "\" on a web page that no Forms button opened");
                    continue;
                }
                if (part.empty() && a.type() == Action.Type.SELECT) path = path.isEmpty() ? new ArrayList<>(List.of(name)) : path;
                part.web = true;
                if (part.empty() && !path.isEmpty() && (a.type() == Action.Type.ENTER || a.type() == Action.Type.CHOOSE)) {
                    part.responsibility = path.getFirst();
                    part.menu = String.join(">", path.subList(1, path.size()));
                    path = List.of();
                }
                if (a.type() == Action.Type.ENTER || a.type() == Action.Type.CHOOSE) {
                    if (a.secret() || name.isEmpty()) continue;
                    Field f = part.fields.computeIfAbsent(name, k -> new Field());
                    f.title = name;
                    if (!f.value.isEmpty() && !f.value.equals(a.value())) dropped.add(name + ": \"" + f.value + "\" was changed to \"" + a.value() + "\"");
                    else if (f.value.isEmpty()) part.webSteps.add(step("op", a.type() == Action.Type.CHOOSE ? "choose" : "enter", "field", name, "value", "{" + camel(name) + "}"));
                    f.value = a.value();
                } else if (a.type() == Action.Type.SELECT && !name.isEmpty()) {
                    part.webSteps.add(step("op", "select", "target", name));
                }
                continue;
            }
            forms = true;
            page = null;
            String at = window(a.window());
            switch (a.type()) {
                case ENTER, CHOOSE -> {
                    if (at.equalsIgnoreCase("Navigator") || name.isEmpty() || a.secret()) continue;
                    if (name.matches("(?i)ok|yes|no|cancel|continue|close")) continue; // a key pressed on a box
                    if (name.matches("(?i).*\\bfind") && (name.length() > 30 || a.value().endsWith("%")) || name.equalsIgnoreCase("Find")) {
                        dropped.add("A search in a list of values (\"" + a.value() + "\")");
                        continue;
                    }
                    if (part.function.isEmpty() && !part.webSteps.isEmpty()) { // the web work before Forms is its own record
                        parts.add(part);
                        part = new Part();
                        found++;
                        moved = false;
                    }
                    if (part.saved && moved && !at.equalsIgnoreCase(part.function)) {
                        if (join.contains(++found)) part.saved = false;
                        else {
                            parts.add(part);
                            part = new Part();
                        }
                        moved = false;
                    }
                    if (part.function.isEmpty()) {
                        part.function = at;
                        if (!path.isEmpty()) {
                            part.responsibility = path.getFirst();
                            part.menu = String.join(">", path.subList(1, path.size()));
                            path = List.of(); // the path led to this form only
                        }
                    }
                    String raw0 = a.label(), on = raw0.matches("(?i).*\\S tab page .*") ? raw0.replaceFirst("(?i)\\s+tab page .*", "") : tab;
                    int row = row(a.locator());
                    String id = row == 0 ? name : name + "#" + row, value = a.value();
                    String seen = shown.getOrDefault(at + "|" + name, "");
                    if (seen.toLowerCase().startsWith(value.toLowerCase()) && row == 0) value = seen; // completed from a list
                    Field f = part.fields.computeIfAbsent(id, k -> new Field());
                    // picking from a list finishes what was typed; it is not a correction
                    if (!f.value.isEmpty() && !f.value.equals(value) && !a.locator().startsWith("list")) {
                        dropped.add(name + (row > 0 ? " on line " + row : "") + ": \"" + f.value + "\" was changed to \"" + value + "\"");
                        questions.add(name + " was entered twice. Only the last value is kept; check that the first one was not needed.");
                    }
                    f.title = name;
                    f.row = row;
                    f.value = value;
                    if (!on.isEmpty()) f.tab = on;
                    part.touched = true;
                }
                case SELECT, UNMATCHED -> {
                    if (name.isEmpty()) continue;
                    if (tabs.contains(name)) {
                        tab = name;
                        continue;
                    }
                    if (at.equalsIgnoreCase("Navigator") || name.matches("(?i)navigator|find")) {
                        moved = true;
                        continue;
                    }
                    if (name.equalsIgnoreCase("Save")) {
                        part.saved = true;
                        continue;
                    }
                    if (name.matches("(?i)ok|yes|no|cancel|x|continue|close")) {
                        if (part.touched) questions.add("A box was answered with \"" + name + "\". If it was an error you then corrected, nothing needs doing.");
                        continue;
                    }
                    boolean isButton = a.type() == Action.Type.SELECT || a.label().matches("(?i).*\\salt \\w$");
                    if (!isButton) continue; // a click that only moved the cursor
                    String title = name.replaceFirst("\\.\\.\\.$", "");
                    if (title.equalsIgnoreCase("Approve")) {
                        part.approve = true; // never a step: a run approves only when asked
                    } else if (part.saved) {
                        Field f = part.fields.computeIfAbsent(name, k -> new Field());
                        f.title = title;
                        f.type = "button";
                        f.value = "yes";
                        button = name;
                    } else {
                        (part.touched ? part.after : part.before).add(step("op", "click", "target", name));
                        button = name;
                    }
                }
                case PRESS -> {
                    String pressed = a.value();
                    if (saves("KEY", pressed)) part.saved = true;
                    else if (pressed.equals("F4")) moved = true;
                    else if (pressed.matches("F6|F7|F8")) {
                        // Clear record, block or form: what was entered there was given up.
                        int last = part.fields.values().stream().mapToInt(f -> f.row).reduce(0, (x, y) -> y);
                        part.fields.entrySet().removeIf(e -> {
                            boolean gone = pressed.equals("F8") || (pressed.equals("F7") ? e.getValue().row > 0 : e.getValue().row == last);
                            if (gone) dropped.add(e.getValue().title + ": \"" + e.getValue().value + "\" was cleared (" + pressed + ")");
                            return gone;
                        });
                    } else if (pressed.equals("F5") && !part.fields.isEmpty()) {
                        String id = new ArrayList<>(part.fields.keySet()).getLast();
                        Field f = part.fields.remove(id);
                        dropped.add(f.title + ": \"" + f.value + "\" was cleared");
                    }
                }
                default -> { }
            }
        }
        if (!part.empty()) parts.add(part);
        if (parts.isEmpty()) throw new IllegalStateException("Nothing was entered while recording, so there is nothing to draft.");
        carried(parts, saved);
        doubts(parts, questions);
        for (Said m : messages) {
            Part p = parts.stream().filter(x -> x.function.equalsIgnoreCase(m.window())).findFirst().orElse(parts.getFirst());
            // What was entered next is how the person got past it.
            String next = raw.stream().filter(e -> e.ts() > m.ts() && (e.type().equals("CHAR") || e.type().equals("CHANGE"))
                    && !label(e.label()).equalsIgnoreCase("Find")).map(e -> label(e.label())).findFirst().orElse("");
            String line = "a message appeared" + (m.field().isEmpty() ? "" : " after " + m.field()) + ": \"" + m.text() + "\""
                    + (next.isEmpty() ? "" : ". The next entry was " + next);
            p.said.add(line);
            questions.add(Character.toUpperCase(line.charAt(0)) + line.substring(1) + ". It is kept in the skill's notes.");
        }
        JsonObject out = new JsonObject();
        JsonArray all = new JsonArray();
        for (int i = 0; i < parts.size(); i++) all.add(skill(parts.get(i)));
        out.add("parts", all);
        out.add("dropped", array(dropped));
        out.add("questions", array(questions.stream().distinct().toList()));
        return out;
    }

    /** A value an earlier record showed after saving, entered in a later one, is passed on rather than asked for. */
    private static void carried(List<Part> parts, Map<String, Map<String, String>> saved) {
        for (int i = 1; i < parts.size(); i++) {
            Part later = parts.get(i);
            for (var f : later.fields.values()) for (int n = 0; n < i; n++) {
                Part earlier = parts.get(n);
                for (var shown : saved.getOrDefault(earlier.function, Map.of()).entrySet()) {
                    if (f.value.length() < 3 || !shown.getValue().equals(f.value)
                            || earlier.fields.values().stream().anyMatch(e -> e.value.equals(f.value))) continue;
                    earlier.number = shown.getKey();
                    later.pass.add(new String[] {(n + 1) + ".number", (f.row > 0 ? "line." : "header.") + camel(f.title)});
                    f.value = "";
                    break;
                }
            }
        }
    }

    /** What a person has to look at, because a recording cannot tell. */
    private static void doubts(List<Part> parts, List<String> questions) {
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            String which = parts.size() > 1 ? "Skill " + (i + 1) + ": " : "";
            if (!p.web && !p.function.isEmpty() && p.menu.isEmpty())
                questions.add(which + "no menu path was seen. Check that \"" + p.function + "\" is the function's name, and add the menu path.");
            for (List<JsonObject> list : List.of(p.before, p.after)) for (JsonObject s : list)
                questions.add(which + "every run will click \"" + VisionAgent.str(s, "target") + "\". Delete that step if it is not always needed.");
        }
    }

    private static int row(String locator) {
        var m = java.util.regex.Pattern.compile("(?:^|;)row:(\\d+)").matcher(locator == null ? "" : locator);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static String add(String list, String more) {
        return list.isEmpty() ? more : list + ", " + more;
    }

    private static JsonObject skill(Part p) {
        boolean web = p.function.isEmpty();
        JsonObject form = new JsonObject(), header = new JsonObject(), line = new JsonObject(), headerValues = new JsonObject();
        Map<Integer, JsonObject> rows = new TreeMap<>();
        for (Field f : p.fields.values()) {
            String key = camel(f.title);
            JsonObject entry = new JsonObject();
            entry.addProperty("title", f.title);
            if (!web) entry.addProperty("label", f.title);
            if (!f.type.isEmpty()) entry.addProperty("type", f.type);
            if (f.value.matches("\\d+([.,]\\d+)?") && f.type.isEmpty()) entry.addProperty("type", "number");
            if (!f.tab.isEmpty()) entry.addProperty("tab", f.tab);
            if (!f.then.isEmpty()) entry.addProperty("then", "click " + f.then);
            entry.add("aliases", new JsonArray());
            (f.row > 0 ? line : header).add(key, entry);
            (f.row > 0 ? rows.computeIfAbsent(f.row, k -> new JsonObject()) : headerValues).addProperty(key, f.value);
        }
        String where = web ? p.webSteps.isEmpty() ? "the page" : "the web page" : p.function;
        if (web) form.addProperty("app", "web");
        form.addProperty("about", (web ? "look up a record in " : "create a record in ") + where);
        if (!p.responsibility.isEmpty()) form.addProperty("responsibility", p.responsibility);
        if (!p.menu.isEmpty()) form.addProperty("menu", p.menu);
        if (!web) form.addProperty("function", p.function);
        form.addProperty("record", "record");
        if (!web) form.addProperty("number", p.number.isEmpty() ? "Number" : p.number);
        if (p.approve) form.addProperty("approve", "true");
        form.add("header", header);
        form.add("line", line);
        if (web) {
            JsonArray steps = new JsonArray();
            p.webSteps.forEach(steps::add);
            steps.add(step("op", "report"));
            form.add("steps", steps);
        } else {
            for (var list : Map.of("before", p.before, "after", p.after).entrySet()) if (!list.getValue().isEmpty()) {
                JsonArray steps = new JsonArray();
                list.getValue().forEach(steps::add);
                form.add(list.getKey(), steps);
            }
        }
        JsonObject values = new JsonObject(), out = new JsonObject();
        values.add("header", headerValues);
        JsonArray lines = new JsonArray();
        rows.values().forEach(lines::add);
        values.add("lines", lines);
        out.add("dictionary", form);
        out.addProperty("sheet", Sheet.write(form));
        out.add("values", values);
        out.addProperty("name", web ? "web lookup" : p.function);
        out.addProperty("approve", p.approve);
        JsonArray pass = new JsonArray();
        p.pass.forEach(x -> pass.add(step("from", x[0], "to", x[1])));
        out.add("pass", pass);
        out.add("messages", array(p.said));
        return out;
    }

    private static JsonObject step(String... pairs) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) o.addProperty(pairs[i], pairs[i + 1]);
        return o;
    }

    private static JsonArray array(List<String> all) {
        JsonArray a = new JsonArray();
        all.forEach(a::add);
        return a;
    }
}
