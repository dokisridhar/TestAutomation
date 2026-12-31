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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
    /** What each drop-down showed at the last look: a choice in one is seen only as a change of its value. */
    private static final Map<String, String> CHOSEN = new HashMap<>();

    /** Markers put among the events: the responsibility in effect, and a page that a Forms click opened. */
    static final String AT = "at:", SWITCHED = "switched:", PAGE = "page:", CLOSED = "closed:", LIST = "list:";
    private static final Set<String> LISTS = new HashSet<>(); // windows that were lists of values
    private static String responsibility = "";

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
        CHOSEN.clear();
        opener = null;
        listening = "";
        responsibility = "";
        LISTS.clear();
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
        Map<Page, String> addresses = new HashMap<>();
        Set<Page> shownByForms = new HashSet<>();
        RecorderBar bar = null;
        try {
            try {
                playwright = Playwright.create();
                context = playwright.chromium().connectOverCDP("http://localhost:" + port).contexts().get(0);
                for (Page page : context.pages()) { // what an earlier recording left behind is thrown away
                    OafRecorder web = new OafRecorder(() -> page);
                    web.poll();
                    pages.put(page, web);
                    addresses.put(page, page.url());
                    quietly(page, "() => { document.getElementById('__ebsHide')?.remove(); sessionStorage.removeItem('__ebsstop'); }");
                }
            } catch (PlaywrightException e) {
                context = null;
            }
            boolean formsOn = forms.ensureStarted();
            if (formsOn) forms.drain();
            listening = formsOn && context != null ? "Forms and the browser" : formsOn ? "Forms only" : context != null ? "the browser only" : "";
            ready.countDown();
            if (!listening.isEmpty()) bar = RecorderBar.show(() -> recording = false);
            boolean last = false;
            while (!listening.isEmpty() && !last) {
                last = !recording; // one more pass after Stop, for what was done just before it
                if (forms.ensureStarted()) readForms(client, forms);
                if (context != null) {
                    try {
                        for (Page page : context.pages()) {
                            OafRecorder web = pages.computeIfAbsent(page, p -> new OafRecorder(() -> p));
                            String url = page.url();
                            if (!url.equals("about:blank") && !url.equals(addresses.put(page, url)) && opened()) shownByForms.add(page);
                            EVENTS.addAll(web.poll());
                            readPage(page);
                            if (web.stopRequested()) recording = false;
                        }
                        for (var it = shownByForms.iterator(); it.hasNext(); )
                            if (it.next().isClosed()) {
                                EVENTS.add(marker(CLOSED));
                                it.remove();
                            }
                    } catch (PlaywrightException e) {
                        // a page is closing; the next pass reads the others
                    }
                }
                List<RecordedEvent> so;
                synchronized (EVENTS) {
                    so = new ArrayList<>(EVENTS);
                }
                bar.steps(lines(so));
                if (!last) Thread.sleep(400);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (bar != null) bar.close();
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

    private static RecordedEvent marker(String value) {
        return new RecordedEvent(System.currentTimeMillis(), RecordedEvent.FORMS, "LOGIC", "", "", "", value, "");
    }

    /** A page that appeared or moved on right after a click in Forms was opened by that click. */
    private static boolean opened() {
        synchronized (EVENTS) {
            if (EVENTS.isEmpty()) return false;
            RecordedEvent last = EVENTS.getLast();
            if (!last.source().equals(RecordedEvent.FORMS) || !last.type().equals("CLICK")) return false;
            EVENTS.add(marker(PAGE));
            return true;
        }
    }

    /** The steps so far, in words, for the recorder bar and the screen. */
    static List<String> lines(List<RecordedEvent> raw) {
        List<String> out = new ArrayList<>();
        for (Action a : actions(raw)) {
            String name = label(a.label()), value = a.value();
            switch (a.type()) {
                case ENTER -> out.add(a.secret() ? "Enter a password" : "Enter \"" + value + "\" in " + name);
                case CHOOSE -> out.add("Choose \"" + value + "\" in " + name);
                case SELECT, UNMATCHED, TOOL, ENTRY -> {
                    if (!name.isEmpty()) out.add("Click " + name);
                    else if (a.isForms()) out.add("Click in " + window(a.window()));
                }
                case TREE, CELL -> out.add(Character.toUpperCase(a.value().charAt(0)) + itemClick(a).substring(1));
                case PRESS -> out.add("Press " + value);
                case LOGIC -> {
                    if (value.startsWith(SWITCHED)) out.add("Switch responsibility to " + value.substring(SWITCHED.length()));
                    else if (value.startsWith(PAGE)) out.add("A web page opened");
                    else if (value.startsWith(CLOSED)) out.add("The web page was closed");
                }
                case POINTER -> out.add((value.isEmpty() ? name : "Drag") + " in " + window(a.window()));
                case SCROLL -> out.add("Scroll " + name + " in " + window(a.window()));
                case CAPTURE -> out.add("Capture " + name);
                case GRID -> { // a new or last line shows as its values are entered
                    if (a.label().equals("all")) out.add("Tick all lines in " + window(a.window()));
                    else if (a.label().matches("tick|untick")) out.add((a.label().equals("tick") ? "Tick" : "Untick") + " line " + value);
                }
                default -> { }
            }
        }
        return out;
    }

    /** For the screen: whether a recording is on, and its steps. */
    static JsonObject status() {
        JsonObject out = new JsonObject();
        out.addProperty("recording", recording);
        List<RecordedEvent> so;
        synchronized (EVENTS) {
            so = new ArrayList<>(EVENTS);
        }
        out.add("steps", array(lines(so)));
        return out;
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
        var rows = HybridAgent.listRows(s);
        FormsSnapshot.Element find = HybridAgent.field(s, "Find", 0);
        boolean open = !rows.isEmpty() || find != null;
        if (open) {
            String in = window((find != null ? find : rows.getFirst()).window());
            if (LISTS.add(in)) EVENTS.add(marker(LIST + in));
        }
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
            // Read from the Navigator's title, so a switch is seen however it was made.
            String now = HybridAgent.currentResponsibility(s);
            if (!now.isEmpty() && !now.equals(responsibility)) {
                EVENTS.add(marker((responsibility.isEmpty() ? AT : SWITCHED) + now));
                responsibility = now;
            }
            readList(s);
            synchronized (EVENTS) {
                picks(s, EVENTS, CHOSEN);
            }
            String listed = HybridAgent.processMessages(s);
            // A list of values is drawn like a box, but says nothing went wrong.
            boolean list = !HybridAgent.listRows(s).isEmpty() || HybridAgent.field(s, "Find", 0) != null;
            said("forms", listed != null ? listed : list ? null : HybridAgent.popup(s), "Forms");
            if (!SAVED.isEmpty()) readSaved(s);
        });
    }

    /**
     * A drop-down's open items cannot be seen, only its value. After a click or a letter on one, a new value, or a
     * second click on an unnamed item, is the choice: it replaces the events that made it.
     */
    static void picks(FormsSnapshot s, List<RecordedEvent> events, Map<String, String> values) {
        Map<String, List<FormsSnapshot.Element>> lists = new LinkedHashMap<>();
        for (FormsSnapshot.Element e : s.elements())
            if (e.kind().equals("LIST") && !label(e.label()).isEmpty())
                lists.computeIfAbsent(key(e.window(), e.label()), k -> new ArrayList<>()).add(e);
        lists.forEach((name, rows) -> {
            rows.sort(Comparator.comparingInt(FormsSnapshot.Element::y));
            for (int row = 0; row < rows.size(); row++) {
                String now = rows.get(row).text() == null ? "" : rows.get(row).text().trim();
                String was = values.put(name + "#" + row, now);
                int touch = -1;
                for (int i = events.size() - 1; i >= 0; i--) {
                    RecordedEvent e = events.get(i);
                    if (!e.source().equals(RecordedEvent.FORMS) || !key(e.window(), e.label()).equals(name)) continue;
                    if (e.type().equals("CHANGE")) break;
                    if (e.type().equals("CLICK") || e.type().equals("CHAR")) {
                        touch = i;
                        break;
                    }
                }
                if (touch < 0 || now.isEmpty()) continue;
                RecordedEvent on = events.get(touch), item = null;
                for (int i = touch + 1; i < events.size() && item == null; i++)
                    if (events.get(i).source().equals(RecordedEvent.FORMS) && events.get(i).type().equals("CLICK")) item = events.get(i);
                boolean reselected = rows.size() == 1 && item != null && item == events.get(touch + 1) && item.label().isBlank();
                if (!reselected && (was == null || was.equals(now))) continue;
                if (item != null && (item.label().isBlank() || item.label().equalsIgnoreCase(now))) events.remove(item);
                // the clicks and letters that opened and picked, back to the choice before this one
                for (int i = events.size() - 1; i >= 0; i--) {
                    RecordedEvent e = events.get(i);
                    if (!key(e.window(), e.label()).equals(name)) continue;
                    if (e.type().equals("CHANGE")) break;
                    if (e.type().equals("CLICK") || e.type().equals("CHAR")) events.remove(i);
                }
                events.add(new RecordedEvent((item == null ? on : item).ts() + 1, RecordedEvent.FORMS, "CHANGE", "SELECT",
                        on.window(), on.label(), now, rows.size() > 1 ? "list;row:" + (row + 1) : "list"));
            }
        });
    }

    /** A detail the recorder put in a locator, such as x, y, row or state; empty when it is not there. */
    private static String hint(String locator, String name) {
        var m = java.util.regex.Pattern.compile("(?:^|;)" + name + ":([^;]*)").matcher(locator == null ? "" : locator);
        return m.find() ? m.group(1) : "";
    }

    /**
     * The actions of a recording. A tick box that stands alone is a value, yes or no, and not a click: a click played
     * on a box that is already as wanted would undo it. The boxes of a table stay clicks, with their line.
     */
    private static List<Action> actions(List<RecordedEvent> raw) {
        return RecordingAnalyzer.analyze(corrected(raw)).stream().map(a ->
                a.type() == Action.Type.SELECT && a.isForms() && !hint(a.locator(), "state").isEmpty() && hint(a.locator(), "rows").equals("1")
                        ? new Action(Action.Type.ENTER, a.source(), a.window(), a.label(), ticked(a), "list", false) : a).toList();
    }

    /** What a click on a tick box leaves it as: the recorder saw it just before. */
    private static String ticked(Action a) {
        return hint(a.locator(), "state").equals("true") ? "no" : "yes";
    }

    /** The step for a box on one line of a table: the recording says which line and, for one click, the new state. */
    private static JsonObject tick(String name, int line, String value) {
        JsonObject s = step("op", "set", "field", name, "value", value);
        s.addProperty("line", line);
        return s;
    }

    /** A click, double click, right click or drag where no name is known, at its place in the Forms window. */
    private static JsonObject pointer(String gesture, Action a) {
        JsonObject s = step("op", "pointer", "gesture", gesture, "x", hint(a.locator(), "x"), "y", hint(a.locator(), "y"));
        String[] to = a.value().split(",");
        if (gesture.equals("drag") && to.length == 2) {
            s.addProperty("toX", to[0]);
            s.addProperty("toY", to[1]);
        }
        return s;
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
            keep(EVENTS);
            return draft(new ArrayList<>(EVENTS), new HashSet<>(TABS), new HashMap<>(SHOWN), new LinkedHashMap<>(SAVED), join,
                    new ArrayList<>(SAID));
        }
    }

    /** The recording as it arrived, so that a step that is missing from a draft can be traced. Secrets are masked. */
    private static void keep(List<RecordedEvent> events) {
        try {
            Path folder = Files.createDirectories(Path.of(".ta-profile/assistant-recordings"));
            Files.writeString(folder.resolve("recording-" + System.currentTimeMillis() + ".json"), new Gson().toJson(events));
        } catch (IOException e) {
            System.out.println("The recording was not saved: " + e.getMessage());
        }
    }

    // ---- drafting ----

    static String window(String title) {
        return title.replaceFirst("\\s+-\\s+.*$", "").replaceFirst("\\s*\\([^()]*\\)\\s*$", "").trim();
    }

    /** A tree entry or grid cell as a click target: "expand tree entry Service", "select grid cell Number = 12". */
    static String itemClick(Action a) {
        return a.value() + (a.type() == Action.Type.TREE ? " tree entry " : " grid cell ") + a.label();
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
            // one click on a tick box can be reported twice, the second time with its new state
            RecordedEvent previous = out.isEmpty() ? null : out.getLast();
            if (previous != null && e.type().equals("CLICK") && e.kind().equals("CHECK") && previous.type().equals("CLICK")
                    && previous.kind().equals("CHECK") && e.ts() - previous.ts() < 800 && key(e.window(), e.label()).equals(key(previous.window(), previous.label()))
                    && hint(e.locator(), "row").equals(hint(previous.locator(), "row"))) continue;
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
        String window = "", key = ""; // the window it was entered in, and its name in the skill
        String title, tab = "", type = "", value = "", then = "";
        int row; // 0: a field of the record itself
    }

    private static final class Part {
        boolean web, saved, approve, touched;
        String function = "", menu = "", responsibility = "";
        final Map<String, Field> fields = new LinkedHashMap<>(); // "label" or "label#row"
        final List<JsonObject> steps = new ArrayList<>(), webSteps = new ArrayList<>(); // Forms steps as done, web steps as done
        int fillAt = -1; // where the lines of a table and the work on web pages belong among the steps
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
        Map<String, String> openTab = new HashMap<>(); // the tab last chosen in each window
        String button = null; // the last Forms button pressed: web events after it are its page
        Field page = null;
        boolean moved = false, forms = false; // moved: went elsewhere since the save
        int found = 1;
        String current = ""; // the responsibility in effect

        List<Action> actions = actions(raw);
        // Lines are numbered by where they are on screen, which stops counting up once a table scrolls.
        String lineWindow = "";
        int lastLine = 0, offset = 0;
        boolean newLine = false;
        Set<String> lists = new HashSet<>(); // what was done inside a list of values is how the value was chosen
        for (Action a : actions) if (a.type() == Action.Type.LOGIC && a.value().startsWith(LIST)) lists.add(a.value().substring(LIST.length()));
        for (Action a : actions) {
            String name = label(a.label());
            if (a.type() == Action.Type.LOGIN) continue;
            if (a.type() == Action.Type.LOGIC) {
                if (a.value().startsWith(LIST)) {
                    continue;
                } else if (a.value().startsWith(PAGE) || a.value().startsWith(CLOSED)) {
                    for (int i = part.steps.size() - 1; i >= 0; i--) {
                        JsonObject s = part.steps.get(i);
                        if (!Assistant.str(s, "op").equals("click")) continue;
                        if (a.value().startsWith(PAGE)) s.addProperty("opens", "page");
                        else if (s.has("opens")) s.addProperty("opens", "page-closed");
                        break;
                    }
                } else {
                    current = a.value().substring(a.value().indexOf(':') + 1);
                    if (a.value().startsWith(SWITCHED)) {
                        // the clicks that made the switch are one step: the run switches by name
                        part.steps.removeIf(s -> (Assistant.str(s, "target") + Assistant.str(s, "path")).matches("(?i).*switch responsibility.*"));
                        if (part.function.isEmpty() && part.webSteps.isEmpty()) part.steps.clear();
                        else if (part.saved) moved = true;
                        else part.steps.add(step("op", "responsibility", "name", current));
                        path = List.of();
                    }
                }
                continue;
            }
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
                        for (int i = part.steps.size() - 1; i >= 0; i--)
                            if (at.equals(Assistant.str(part.steps.get(i), "target"))) {
                                part.steps.remove(i);
                                if (part.fillAt < 0) part.fillAt = i;
                            }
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
            if (lists.contains(at)) continue;
            switch (a.type()) {
                case ENTER, CHOOSE -> {
                    if (at.equalsIgnoreCase("Navigator") || name.isEmpty() || a.secret()) continue;
                    if (name.matches("(?i)ok|yes|no|cancel|continue|close")) { // a key pressed on a box answers it
                        if (!part.saved) part.steps.add(step("op", "click", "target", name));
                        continue;
                    }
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
                        lineWindow = "";
                        lastLine = offset = 0;
                        part.function = at;
                        if (!path.isEmpty()) {
                            part.responsibility = path.getFirst();
                            part.menu = String.join(">", path.subList(1, path.size()));
                            path = List.of(); // the path led to this form only
                        }
                        if (!current.isEmpty()) part.responsibility = current;
                    }
                    String raw0 = a.label(), on = raw0.matches("(?i).*\\S tab page .*") ? raw0.replaceFirst("(?i)\\s+tab page .*", "") : openTab.getOrDefault(at, "");
                    int row = row(a.locator());
                    if (row > 0) {
                        if (!at.equals(lineWindow)) {
                            lineWindow = at;
                            lastLine = offset = 0;
                        }
                        if (newLine && row + offset <= lastLine) offset = lastLine + 1 - row;
                        row += offset;
                        lastLine = Math.max(lastLine, row);
                        newLine = false;
                    }
                    String id = row == 0 ? name : name + "#" + row, value = a.value();
                    String seen = shown.getOrDefault(at + "|" + name, "");
                    if (seen.toLowerCase().startsWith(value.toLowerCase()) && row == 0) value = seen; // completed from a list
                    Field same = part.fields.get(id);
                    boolean elsewhere = same != null && !same.window.equalsIgnoreCase(at); // the same label in another window
                    Field f = part.fields.computeIfAbsent(elsewhere ? id + "@" + at : id, k -> new Field());
                    String title = elsewhere ? name + " (" + at + ")" : name;
                    f.window = at;
                    f.key = camel(title);
                    // picking from a list finishes what was typed; it is not a correction
                    if (!f.value.isEmpty() && !f.value.equals(value) && !a.locator().startsWith("list")) {
                        dropped.add(name + (row > 0 ? " on line " + row : "") + ": \"" + f.value + "\" was changed to \"" + value + "\"");
                        questions.add(name + " was entered twice. Only the last value is kept; check that the first one was not needed.");
                    }
                    f.title = title;
                    f.row = row;
                    f.value = value;
                    if (!on.isEmpty()) f.tab = on;
                    part.touched = true;
                    if (row > 0) {
                        if (part.fillAt < 0) part.fillAt = part.steps.size();
                    } else if (!part.saved) {
                        String slot = "{" + f.key + "}";
                        if (part.steps.stream().noneMatch(s -> slot.equals(Assistant.str(s, "value"))))
                            part.steps.add(step("op", "set", "field", name, "value", slot));
                    }
                }
                case SELECT, UNMATCHED, TOOL, ENTRY -> { // a toolbar button or list entry is a click by name
                    boolean menu = a.locator().contains("via:hover");
                    if (!hint(a.locator(), "state").isEmpty()) { // a box on one line of a table
                        if (!part.saved) part.steps.add(tick(name, row(a.locator()), ticked(a)));
                        continue;
                    }
                    if (name.isEmpty()) {
                        if (!part.saved && !hint(a.locator(), "x").isEmpty()) part.steps.add(pointer("click", a));
                        else if (!part.saved) dropped.add("A click with no name or position in " + at);
                        continue;
                    }
                    if (tabs.contains(name)) {
                        openTab.put(at, name);
                        continue;
                    }
                    if (at.equalsIgnoreCase("Navigator") || name.matches("(?i)navigator|find")) {
                        moved = true;
                        continue;
                    }
                    if (name.equalsIgnoreCase("Save") || menu && name.matches("(?i).*>\\s*save")) {
                        part.saved = true;
                        continue;
                    }
                    String title = name.replaceFirst("\\.\\.\\.$", "");
                    if (title.equalsIgnoreCase("Approve")) {
                        part.approve = true; // never a step: a run approves only when asked
                        continue;
                    }
                    boolean answer = name.matches("(?i)ok|yes|no|cancel|x|continue|close");
                    if (part.saved) {
                        if (answer) {
                            questions.add("After saving, a box was answered with \"" + name + "\". It is not a step.");
                            continue;
                        }
                        Field f = part.fields.computeIfAbsent(name, k -> new Field());
                        f.title = title;
                        f.type = "button";
                        f.value = "yes";
                        button = name;
                    } else if (menu) { // a submenu is reported with each menu above it: only the whole path is chosen
                        if (!part.steps.isEmpty() && name.startsWith(Assistant.str(part.steps.getLast(), "path") + " >")) part.steps.removeLast();
                        part.steps.add(step("op", "menu", "path", name));
                    } else {
                        part.steps.add(step("op", "click", "target", name));
                        if (!answer) button = name;
                    }
                }
                case TREE, CELL -> {
                    if (!part.saved) part.steps.add(step("op", "click", "target", itemClick(a)));
                }
                case POINTER -> {
                    if (part.saved) continue;
                    if (hint(a.locator(), "x").isEmpty()) dropped.add("A " + a.label() + " with no position in " + at);
                    else part.steps.add(pointer(a.label(), a));
                }
                case GRID -> {
                    if (part.saved) continue;
                    if (a.label().equals("all")) part.steps.add(step("op", "selectall", "window", at));
                    else if (a.label().equals("new")) newLine = true;
                    else if (a.label().equals("last")) {
                        lineWindow = "";
                        lastLine = offset = 0;
                    } else { // the box's name is on the events that ticked it
                        String box = raw.stream().filter(e -> e.kind().equals("CHECK") && window(e.window()).equals(at)
                                && hint(e.locator(), "row").equals(a.value())).map(e -> label(e.label())).findFirst().orElse("");
                        part.steps.add(tick(box, Integer.parseInt(a.value()),
                                a.label().equals("tick") ? "yes" : "no"));
                    }
                }
                case CAPTURE -> {
                    if (!part.saved) part.steps.add(step("op", "read", "field", name));
                }
                case SCROLL -> {
                    if (part.saved || at.equalsIgnoreCase("Navigator")) continue;
                    if (hint(a.locator(), "x").isEmpty()) dropped.add("Scrolling with no position in " + at);
                    else part.steps.add(step("op", "scroll", "direction", a.label(), "notches", a.value(),
                            "x", hint(a.locator(), "x"), "y", hint(a.locator(), "y")));
                }
                case PRESS -> {
                    String pressed = a.value();
                    if (saves("KEY", pressed)) part.saved = true;
                    else if (pressed.equals("F4")) {
                        moved = true;
                        if (!part.saved && !part.function.isEmpty()) part.steps.add(step("op", "key", "key", "F4"));
                    }
                    else if (pressed.matches("F6|F7|F8")) {
                        // Clear record, block or form: what was entered there was given up.
                        int last = part.fields.values().stream().mapToInt(f -> f.row).reduce(0, (x, y) -> y);
                        List<JsonObject> done = part.steps;
                        part.fields.entrySet().removeIf(e -> {
                            boolean gone = pressed.equals("F8") || (pressed.equals("F7") ? e.getValue().row > 0 : e.getValue().row == last);
                            if (gone) {
                                dropped.add(e.getValue().title + ": \"" + e.getValue().value + "\" was cleared (" + pressed + ")");
                                done.removeIf(s -> ("{" + e.getValue().key + "}").equals(Assistant.str(s, "value")));
                            }
                            return gone;
                        });
                    } else if (pressed.equals("F5") && !part.fields.isEmpty()) {
                        String id = new ArrayList<>(part.fields.keySet()).getLast();
                        Field f = part.fields.remove(id);
                        dropped.add(f.title + ": \"" + f.value + "\" was cleared");
                        part.steps.removeIf(s -> ("{" + f.key + "}").equals(Assistant.str(s, "value")));
                    } else if (!part.saved && !part.function.isEmpty()
                            && !pressed.matches("(?i)(shift\\+)?(tab|left|right|up|down|home|end)|ctrl\\+(a|l)|backspace|delete|enter|f5|f6|f7|f8|f9")) {
                        part.steps.add(step("op", "key", "key", pressed));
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
                    if (f.value.length() < 3 || f.value.matches("yes|no") || !shown.getValue().equals(f.value)
                            || earlier.fields.values().stream().anyMatch(e -> e.value.equals(f.value))) continue;
                    earlier.number = shown.getKey();
                    later.pass.add(new String[] {(n + 1) + ".number", (f.row > 0 ? "line." : "header.") + (f.key.isEmpty() ? camel(f.title) : f.key)});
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
            if (p.steps.stream().anyMatch(s -> Assistant.str(s, "op").equals("click")))
                questions.add(which + "every click is a step. Delete any that are not needed on every run.");
            if (p.steps.stream().anyMatch(s -> Assistant.str(s, "op").matches("pointer|scroll")))
                questions.add(which + "some steps act at a place in the Forms window, not on a name. They need the window to be the same size.");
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
            String key = f.key.isEmpty() ? camel(f.title) : f.key;
            JsonObject entry = new JsonObject();
            entry.addProperty("title", f.title);
            // a title told apart by its window is still looked for by its label
            if (!web) entry.addProperty("label", f.window.isEmpty() ? f.title : f.title.replace(" (" + f.window + ")", ""));
            if (!f.window.isEmpty() && !f.window.equalsIgnoreCase(p.function)) entry.addProperty("window", f.window);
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
            // A record that was never saved is finished by its own steps: a run adds no save of its own.
            if (!p.saved && !p.approve) form.addProperty("asRecorded", "yes");
            for (JsonObject s : p.steps) { // a value a step names is asked for, unless an earlier record passes it on
                String slot = Assistant.str(s, "value").replaceAll("[{}]", "");
                if (Assistant.str(s, "op").equals("set") && header.has(slot) && !Assistant.str(headerValues, slot).isEmpty())
                    header.getAsJsonObject(slot).addProperty("required", true);
            }
            int at = p.fillAt < 0 ? p.steps.size() : Math.min(p.fillAt, p.steps.size());
            for (var list : Map.of("before", p.steps.subList(0, at), "after", p.steps.subList(at, p.steps.size())).entrySet())
                if (!list.getValue().isEmpty()) {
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
