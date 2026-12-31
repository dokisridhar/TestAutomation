import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.FormsSnapshot.Element;
import com.centroid.testautomation.core.web.PageMessage;
import com.centroid.testautomation.core.web.PageSettle;
import com.google.gson.*;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Forms button that opens a web page: from Forms to the page and back. Forms is worked through the Forms agent; the
 * page through Playwright, attached to the Chrome that OpenForms.java left running. Nothing here knows a particular
 * page or button: a skill's "page" field names the Forms button that opens it, and "then" what is done after the value.
 *
 * <p>What to do on the page is written as a list: "CM54321" ticks the row of that name, "CM13139 x2" ticks it and sets
 * its quantity, "-CM41020" unticks it, "CN62101 > CM42047" means the row below that parent, "Label=value" fills a box or picks from a list, "click Next" presses a button or
 * link, and "defaults" leaves the page as it is. A question the page asks after a click is answered No unless the skill
 * says Yes, so that nothing incomplete is saved. The person is asked what to do when an action cannot be done, after a
 * No or an error message, and when the actions end with the page still open. Whether the page is done is told as on any
 * OAF page: by its Confirmation box, else by the tab or the last button clicked being gone.
 */
final class WebHandoff {
    /** kind: tick, untick, enter, press or upload. */
    record Action(String kind, String name, String value) {}

    /** What the program says and asks; the run's own progress window, or a test. */
    interface Person {
        void log(String line);
        /** The answer, or an exception when nobody can be asked. */
        String ask(String question) throws Exception;
    }

    static final int ROUNDS = 4;

    /** The actions a text names, in order. */
    static List<Action> actions(String text) {
        List<Action> out = new ArrayList<>();
        for (String part : text.split("[,;\\n]")) {
            String one = part.strip();
            Matcher m;
            if (one.isEmpty() || one.matches("(?i)(the )?defaults?")) continue;
            if ((m = Pattern.compile("(?i)(?:click|press)\\s+(.+)").matcher(one)).matches())
                out.add(new Action("press", m.group(1).strip(), ""));
            else if ((m = Pattern.compile("(?i)(?:upload|attach)\\s+(?:file\\s+)?((?:[/~]|[a-z]:\\\\).*)").matcher(one)).matches())
                out.add(new Action("upload", "", m.group(1).strip()));
            else if ((m = Pattern.compile("([^=]+)=(.*)").matcher(one)).matches())
                out.add(new Action("enter", m.group(1).strip(), m.group(2).strip()));
            else if (one.matches("(?i)(-|without\\s+).*"))
                out.add(new Action("untick", one.replaceFirst("(?i)^(-|without\\s+)\\s*", ""), ""));
            else if ((m = Pattern.compile("(?i)(.+?)\\s+(?:x|qty|quantity)\\s*(\\d+(?:\\.\\d+)?)").matcher(one)).matches())
                out.add(new Action("tick", m.group(1).strip(), m.group(2)));
            else out.add(new Action("tick", one, ""));
        }
        return out;
    }

    /** What was asked for, then what the skill always does afterwards unless that was asked for too. */
    static List<Action> plan(String value, String then) {
        List<Action> out = new ArrayList<>(actions(value));
        for (Action a : actions(then)) if (!out.contains(a)) out.add(a);
        return out;
    }

    // ---- the page ----

    /** Every table row that can be ticked, marked so that it can be clicked, with how far in its first text sits. */
    static final String ROWS = """
            () => {
              const clean = t => (t || '').replace(/\\s+/g, ' ').trim();
              const seen = e => e.getClientRects().length > 0;
              const indent = cell => {
                const walk = document.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
                for (let n = walk.nextNode(); n; n = walk.nextNode()) {
                  if (!/[A-Za-z0-9]/.test(n.textContent)) continue;
                  const range = document.createRange();
                  range.selectNodeContents(n);
                  return Math.round(range.getBoundingClientRect().left);
                }
                return 0;
              };
              document.querySelectorAll('[data-ta-row]').forEach(e => e.removeAttribute('data-ta-row'));
              const out = [];
              for (const tr of document.querySelectorAll('tr')) {
                if (tr.querySelector('tr') || !seen(tr)) continue;
                const box = tr.querySelector('input[type=checkbox], input[type=radio]');
                if (!box) continue;
                const texts = [...tr.cells].map(c => ({ cell: c, text: clean(c.innerText) })).filter(c => /[A-Za-z0-9]/.test(c.text));
                if (!texts.length) continue;
                const quantity = tr.querySelector('input[type=text], input[type=number], input:not([type])');
                tr.setAttribute('data-ta-row', out.length);
                out.push({ name: texts[0].text, description: texts.length > 1 ? texts[1].text : '', indent: indent(texts[0].cell),
                  selected: box.checked, enabled: !box.disabled, quantity: quantity ? quantity.value : '' });
              }
              return JSON.stringify(out);
            }""";

    /** Marks the box or list that goes by this label, and says how many there are. */
    static final String FIELD = """
            name => {
              const clean = t => (t || '').replace(/\\s+/g, ' ').replace(/^\\*\\s*|\\s*:$/g, '').trim().toLowerCase();
              const beside = e => {
                const cell = e.closest('td, th');
                for (let at = cell && cell.previousElementSibling; at; at = at.previousElementSibling)
                  if (!at.querySelector('input, select, textarea') && clean(at.innerText)) return at.innerText;
                return '';
              };
              document.querySelectorAll('[data-ta-field]').forEach(e => e.removeAttribute('data-ta-field'));
              const found = [...document.querySelectorAll('input:not([type=hidden]):not([type=submit]):not([type=button]), select, textarea')]
                .filter(e => e.getClientRects().length > 0)
                .filter(e => [e.labels && e.labels[0] && e.labels[0].innerText, e.getAttribute('aria-label'), e.title, beside(e)]
                  .some(t => t && clean(t) === clean(name)));
              if (found.length === 1) found[0].setAttribute('data-ta-field', '1');
              return found.length;
            }""";

    /** The visible button, else link, of this name; null when the frame has none. */
    static Locator named(Frame frame, String name) {
        for (AriaRole role : new AriaRole[] {AriaRole.BUTTON, AriaRole.LINK}) {
            Locator found = frame.getByRole(role, new Frame.GetByRoleOptions().setName(name).setExact(true))
                    .filter(new Locator.FilterOptions().setVisible(true));
            if (found.count() > 0) return found.first();
        }
        return null;
    }

    static Frame frame(Page page, String button) {
        for (Frame f : page.frames())
            try {
                if (named(f, button) != null) return f;
            } catch (PlaywrightException e) { // a frame that is being replaced
            }
        return null;
    }

    /** The frame to fill in: the one with the most to fill in and press. */
    static Frame working(Page page) {
        int most = 0;
        Frame best = page.mainFrame();
        for (Frame f : page.frames())
            try {
                int n = f.locator("input:visible, select:visible, textarea:visible, button:visible").count();
                if (n > most) {
                    most = n;
                    best = f;
                }
            } catch (PlaywrightException e) { // a frame that is being replaced
            }
        return best;
    }

    static boolean ready(Page page) {
        try {
            for (Frame f : page.frames())
                if (f.locator("input:visible, select:visible, textarea:visible, button:visible").count() > 0) return true;
        } catch (PlaywrightException e) { // still loading
        }
        return false;
    }

    static JsonArray rows(Frame frame) {
        return JsonParser.parseString((String) frame.evaluate(ROWS)).getAsJsonArray();
    }

    /** Waits until the page has stopped redrawing itself. */
    static void settle(Page page, Frame frame) {
        page.waitForTimeout(400);
        PageSettle.await(page); // as the OAF pages are waited for: frames loaded and no longer changing
        String last = null;
        for (long end = System.currentTimeMillis() + 30_000; System.currentTimeMillis() < end; page.waitForTimeout(700)) {
            String now = (String) frame.evaluate("() => document.body.innerText + [...document.querySelectorAll('input')].map(i => i.value + i.checked)");
            if (now.equals(last)) return;
            last = now;
        }
    }

    /** Opens what the page keeps folded, when the skill names a link for that and the page has it. */
    static void expand(Page page, Frame frame, String link) {
        if (link.isEmpty()) return;
        Locator all = frame.getByText(link, new Frame.GetByTextOptions().setExact(true));
        if (all.count() == 0) return;
        all.first().click();
        settle(page, frame);
    }

    /**
     * The rows set further in below row i. A level is a clear step in: a row with an unfold arrow has its text a few
     * pixels left of a row without one, on the same level.
     */
    static List<Integer> under(JsonArray rows, int i) {
        int past = rows.get(i).getAsJsonObject().get("indent").getAsInt() + 12;
        List<Integer> out = new ArrayList<>();
        for (int j = i + 1; j < rows.size() && rows.get(j).getAsJsonObject().get("indent").getAsInt() > past; j++) out.add(j);
        return out;
    }

    /** The rows of this name; "CN62101 > CM42047" means the CM42047 set further in below CN62101. */
    static List<Integer> matching(JsonArray rows, String name) {
        List<Integer> found = new ArrayList<>();
        int below = name.lastIndexOf('>');
        if (below > 0) {
            List<Integer> wanted = matching(rows, name.substring(below + 1).strip());
            for (int i : matching(rows, name.substring(0, below).strip()))
                for (int j : under(rows, i)) if (wanted.contains(j)) found.add(j);
            return found;
        }
        for (String key : new String[] {"name", "description"}) {
            for (int i = 0; i < rows.size(); i++)
                if (rows.get(i).getAsJsonObject().get(key).getAsString().equalsIgnoreCase(name)) found.add(i);
            if (!found.isEmpty()) break;
        }
        return found;
    }

    /** The one row a name means. A tree that closed again is opened once more. */
    static int row(Page page, Frame frame, String name, String expand) {
        List<Integer> found = matching(rows(frame), name);
        if (found.isEmpty()) {
            expand(page, frame, expand);
            found = matching(rows(frame), name);
        }
        if (found.size() == 1) return found.get(0);
        if (found.size() > 1) throw new IllegalStateException(found.size() + " rows are called \"" + name + "\". Write it as Parent > Name.");
        List<String> offered = new ArrayList<>();
        rows(frame).forEach(r -> offered.add(label(r.getAsJsonObject())));
        throw new IllegalStateException("the page has no row \"" + name + "\". It offers: " + String.join("; ", offered));
    }

    static String label(JsonObject row) {
        String name = row.get("name").getAsString(), description = row.get("description").getAsString();
        return description.isEmpty() ? name : name + " (" + description + ")";
    }

    /** Fills in or ticks one thing and checks it took. Returns the row's name for a tick, which Forms may then show; else empty. */
    static String apply(Page page, Frame frame, Action action, String expand, Person person) {
        switch (action.kind()) {
            case "upload" -> {
                choose(page, file(action.value()), person);
                return "";
            }
            case "enter" -> {
                int many = ((Number) frame.evaluate(FIELD, action.name())).intValue();
                if (many != 1) throw new IllegalStateException((many == 0 ? "the page has no box" : "the page has " + many + " boxes")
                        + " labelled " + action.name());
                Locator box = frame.locator("[data-ta-field]");
                if (box.evaluate("e => e.tagName").equals("SELECT")) box.selectOption(new com.microsoft.playwright.options.SelectOption().setLabel(action.value()));
                else {
                    box.fill(action.value());
                    box.press("Tab");
                }
                settle(page, frame);
                person.log("   " + action.name() + " = " + action.value());
                return "";
            }
            default -> {
                return tick(page, frame, action, expand, person);
            }
        }
    }

    static String tick(Page page, Frame frame, Action action, String expand, Person person) {
        boolean remove = action.kind().equals("untick");
        int at = row(page, frame, action.name(), expand);
        JsonObject row = rows(frame).get(at).getAsJsonObject();
        String name = row.get("name").getAsString(), mine = "[data-ta-row='" + at + "']";
        if (row.get("selected").getAsBoolean() == remove) {
            if (!row.get("enabled").getAsBoolean()) throw new IllegalStateException(label(row) + " cannot be changed on the page");
            frame.locator(mine + " input[type=checkbox], " + mine + " input[type=radio]").first().click();
            settle(page, frame);
            row = rows(frame).get(row(page, frame, name, expand)).getAsJsonObject();
            if (row.get("selected").getAsBoolean() == remove)
                throw new IllegalStateException(label(row) + " did not " + (remove ? "clear" : "stay ticked"));
        }
        if (!action.value().isEmpty() && !row.get("quantity").getAsString().equals(action.value())) {
            at = row(page, frame, name, expand);
            Locator box = frame.locator("[data-ta-row='" + at + "']").locator("input[type=text], input[type=number], input:not([type])").first();
            box.fill(action.value());
            box.press("Tab");
            settle(page, frame);
            String shown = rows(frame).get(row(page, frame, name, expand)).getAsJsonObject().get("quantity").getAsString();
            if (!shown.equals(action.value()))
                throw new IllegalStateException(name + " shows quantity \"" + shown + "\" instead of " + action.value());
        }
        person.log("   " + (remove ? "unticked " : "ticked ") + label(row) + (action.value().isEmpty() ? "" : ", quantity " + action.value()));
        return remove ? "" : name;
    }

    static final int NEAR = 4;
    static final String SKIP = "Carry on without it", STOP = "Stop the run";

    /**
     * Does one action. When it cannot be done the person says what instead. When nobody can be asked, what went wrong
     * is the error. Adds what was ticked; true when the action was a click that the page is done after.
     */
    static boolean attempt(Page page, Action action, String expand, String answer, boolean last, Person person,
            List<String> ticked) throws Exception {
        for (int tries = 1; ; tries++) {
            try {
                if (action.kind().equals("press")) return press(page, action.name(), expand, answer, last, person, ticked);
                String name = apply(page, working(page), action, expand, person);
                if (!name.isEmpty()) ticked.add(name);
                return false;
            } catch (IllegalStateException mistake) {
                List<String> near = action.kind().endsWith("tick") ? near(rows(working(page)), action.name()) : List.of();
                List<String> labels = new ArrayList<>(near);
                labels.add(SKIP);
                labels.add(STOP);
                String chosen = choose(person, mistake.getMessage().split(" It offers: ")[0] + "\n"
                        + (near.isEmpty() ? "Type what to do instead (codes to tick, Label=value, click Name), or choose."
                                : "Which one is meant? Choose, or type another code."), labels, mistake.getMessage());
                if (chosen.equals(SKIP)) {
                    person.log("   left out on your word: " + action.name());
                    return false;
                }
                if (near.contains(chosen)) { // the row's own name, with the quantity that was asked for
                    for (var r : rows(working(page))) {
                        JsonObject row = r.getAsJsonObject();
                        if (label(row).equals(chosen))
                            action = new Action(action.kind(), row.get("name").getAsString(), action.value());
                    }
                } else {
                    List<Action> instead = actions(chosen);
                    if (instead.size() == 1) action = instead.get(0);
                    else if (instead.size() > 1) {
                        boolean done = false;
                        for (int i = 0; i < instead.size(); i++)
                            done = attempt(page, instead.get(i), expand, answer, last && i == instead.size() - 1, person, ticked);
                        return done;
                    }
                }
                if (tries >= ROUNDS) throw new Ended(mistake.getMessage());
            }
        }
    }

    /** The rows closest to a name that no row has, by code or description; none when some row has it. */
    static List<String> near(JsonArray rows, String name) {
        if (!matching(rows, name).isEmpty()) return List.of();
        Map<String, String> labels = new LinkedHashMap<>();
        for (String key : new String[] {"name", "description"})
            for (int i = 0; i < rows.size(); i++) {
                JsonObject row = rows.get(i).getAsJsonObject();
                if (!row.get(key).getAsString().isBlank()) labels.putIfAbsent(row.get(key).getAsString().trim(), label(row));
            }
        return Names.closest(name, labels.keySet(), NEAR).stream().map(labels::get).distinct().toList();
    }

    /** For each row the page's question speaks of, what may be chosen under it: the rows set further in below it. */
    static String choicesFor(JsonArray rows, String question) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            JsonObject at = rows.get(i).getAsJsonObject();
            String description = at.get("description").getAsString();
            if (description.isEmpty() || !question.toLowerCase().contains(description.toLowerCase())) continue;
            List<String> under = new ArrayList<>();
            for (int j : under(rows, i)) under.add(label(rows.get(j).getAsJsonObject()));
            if (!under.isEmpty()) out.append("\n- ").append(description).append(": ").append(String.join("; ", under));
        }
        return out.toString();
    }

    /** The text of the Yes/No question the page is asking, or empty. */
    static String question(Page page) {
        for (Frame f : page.frames())
            try {
                Locator no = f.getByRole(AriaRole.BUTTON, new Frame.GetByRoleOptions().setName("No").setExact(true))
                        .filter(new Locator.FilterOptions().setVisible(true));
                if (no.count() > 0) return (String) no.first().evaluate(
                        "e => { let at = e; while (at.parentElement && at.innerText.length < 80) at = at.parentElement; return at.innerText; }");
            } catch (PlaywrightException e) { // the page is closing
            }
        return "";
    }

    /** The message box or APP-/ORA- error that a frame of the page shows. */
    static Optional<PageMessage> said(Page page) {
        if (page.isClosed()) return Optional.empty();
        Optional<PageMessage> first = Optional.empty();
        for (Frame f : page.frames())
            try {
                Optional<PageMessage> m = PageMessage.parse((String) f.evaluate("() => document.body ? document.body.innerText : ''"));
                if (error(m)) return m;
                if (first.isEmpty()) first = m;
            } catch (PlaywrightException e) { // a frame that is being replaced
            }
        return first;
    }

    static boolean error(Optional<PageMessage> m) {
        return m.isPresent() && m.get().severity().equals("ERROR");
    }

    static String words(PageMessage m) {
        return m.code().isEmpty() || m.text().contains(m.code()) ? m.text() : m.code() + " " + m.text();
    }

    /** A message that was there before the click counts again only when it has outlasted any redraw. */
    static final int STALE_MILLIS = 8_000;

    /** How long a last click may take to close the page or confirm. */
    static final int WAIT_MILLIS = 90_000;
    static final String DONE = "Carry on, the page is done";

    /** Ends the work on the page: asking again would not help. */
    static final class Ended extends RuntimeException {
        Ended(String message) {
            super(message);
        }
    }

    /**
     * The actions on the open page, in order. Every button and link is treated alike. When the actions end and the page
     * is still open with nothing to show that it is done, the person says what next. "answer" is what a Yes/No question
     * gets: No, or Yes. Returns the names ticked, to look for in Forms.
     */
    static List<String> work(Page page, List<Action> wanted, String expand, String answer, Person person) throws Exception {
        Frame frame = working(page);
        settle(page, frame);
        expand(page, frame, expand);
        List<String> ticked = new ArrayList<>();
        Deque<Action> todo = new ArrayDeque<>(wanted);
        boolean done = false;
        for (int round = 1; !Assistant.stop; round++) {
            while (!todo.isEmpty() && !page.isClosed()) {
                Action next = todo.poll();
                done = attempt(page, next, expand, answer, todo.isEmpty(), person, ticked);
            }
            if (done || page.isClosed()) return ticked;
            String open = "The page is still open, and nothing on it says it is done. It says: " + messages(page);
            String unsure = open + " It may or may not have been saved.";
            if (round > ROUNDS) throw new Ended(unsure);
            String typed = choose(person, open + "\nCheck the page. Type what to do next (for example click Apply), or choose.",
                    List.of(DONE, STOP), unsure);
            if (typed.equals(DONE)) return ticked;
            todo.addAll(actions(typed));
        }
        throw new Ended("stopped by the user");
    }

    /** Asks with buttons. Returns the button's words or what was typed; ends the work on stop, or with nobody to ask. */
    static String choose(Person person, String question, List<String> labels, String otherwise) {
        // The page shows the text above the buttons only, so the list of choices comes last.
        StringBuilder text = new StringBuilder(question);
        for (int i = 0; i < labels.size(); i++) text.append("\n  ").append(i + 1).append(". ").append(labels.get(i));
        person.log("CHOICES " + new Gson().toJson(labels));
        String typed;
        try {
            typed = person.ask(text.toString()).strip();
        } catch (Exception nobody) {
            throw new Ended(otherwise);
        }
        int n = typed.matches("\\d{1,3}") ? Integer.parseInt(typed) : 0;
        String chosen = n >= 1 && n <= labels.size() ? labels.get(n - 1) : typed;
        if (chosen.equals(STOP) || chosen.equalsIgnoreCase("stop")) throw new Ended("stopped at: " + otherwise);
        return chosen;
    }

    /**
     * Clicks a button or link and sees what the page makes of it: the same for every one. After an error, or a question
     * answered No, the person says what else to do and it is clicked again. True when the page is done with: closed,
     * confirmed, or, after the last action, without that button.
     */
    static boolean press(Page page, String name, String expand, String answer, boolean last, Person person,
            List<String> ticked) throws Exception {
        boolean yes = answer.equalsIgnoreCase("yes");
        for (int round = 1; !Assistant.stop; round++) {
            Frame frame = frame(page, name);
            if (frame == null) throw new IllegalStateException("the page has no button or link " + name);
            Optional<PageMessage> before = said(page);
            person.log("   clicking " + name);
            named(frame, name).click();
            long clicked = System.currentTimeMillis();
            boolean saidYes = false;
            String asked = "", wrong = "";
            while (asked.isEmpty() && wrong.isEmpty()) {
                if (page.isClosed()) return true;
                try {
                    if (last) {
                        page.waitForTimeout(500);
                        PageSettle.await(page);
                    } else settle(page, working(page));
                    if (!saidYes) asked = question(page);
                    if (!asked.isEmpty()) {
                        if (!yes) break;
                        person.log("[WEB PAGE] the page asked, and was answered Yes: " + asked.replaceAll("\\s+", " "));
                        named(frame(page, "Yes"), "Yes").click();
                        saidYes = true;
                        asked = "";
                        continue;
                    }
                    Optional<PageMessage> message = said(page);
                    boolean old = message.equals(before) && System.currentTimeMillis() - clicked < STALE_MILLIS;
                    boolean gone = frame(page, name) == null;
                    if (error(message) && !old) wrong = words(message.get());
                    else if (message.isPresent() && message.get().severity().equals("CONFIRMATION") && (gone || !old)) {
                        person.log("   the page confirms: " + words(message.get()));
                        return true;
                    } else if (!last) {
                        if (!error(message) || System.currentTimeMillis() - clicked >= STALE_MILLIS) return false;
                    } else if (gone) { // look once more: a page that is reloading has no button either
                        page.waitForTimeout(2000);
                        PageSettle.await(page);
                        if (page.isClosed() || frame(page, name) == null && !error(said(page))) return true;
                    }
                } catch (PlaywrightException e) { // the page went away under the look
                    if (page.isClosed()) return true;
                }
                if (System.currentTimeMillis() - clicked > WAIT_MILLIS) return false;
            }
            if (!asked.isEmpty()) {
                named(frame(page, "No"), "No").click(); // nothing the page has doubts about is saved
                // The page takes a moment to close its question and give the button back.
                for (long end = System.currentTimeMillis() + 30_000; frame(page, name) == null || !question(page).isEmpty(); ) {
                    if (System.currentTimeMillis() > end) break;
                    page.waitForTimeout(500);
                }
                person.log("[WEB PAGE] the page asked, and was answered No: " + asked.replaceAll("\\s+", " "));
            } else person.log("[WEB PAGE] the page shows an error: " + wrong);
            frame = working(page);
            settle(page, frame);
            expand(page, frame, expand);
            String text = "The page did not accept " + name + ":\n" + (asked.isEmpty() ? wrong : asked.strip())
                    + choicesFor(rows(frame), asked.isEmpty() ? wrong : asked);
            if (round >= ROUNDS) throw new Ended(text + "\nStill not accepted after " + ROUNDS + " tries.");
            List<Action> instead = actions(choose(person, text + "\nType what else to do, separated by commas (codes to tick, "
                    + "Label=value); " + name + " is then clicked again. Or stop.", List.of(STOP), text));
            boolean clicks = instead.stream().anyMatch(a -> a.kind().equals("press"));
            boolean done = false;
            for (int i = 0; i < instead.size(); i++)
                done = attempt(page, instead.get(i), expand, answer, clicks && last && i == instead.size() - 1, person, ticked);
            if (clicks || page.isClosed()) return done; // the person said what to click
        }
        throw new Ended("stopped by the user");
    }

    static String messages(Page page) {
        try {
            var said = page.locator("[role=alert]:visible, [role=alertdialog]:visible, [role=dialog]:visible").allInnerTexts();
            return said.isEmpty() ? "no message" : String.join(" ", said).replaceAll("\\s+", " ");
        } catch (PlaywrightException e) {
            return "no message";
        }
    }

    // ---- a file ----

    /** The file a path names; it has to be there before anything is opened or sent. */
    static Path file(String path) {
        Path file = Path.of(path.startsWith("~/") ? System.getProperty("user.home") + path.substring(1) : path);
        if (!Files.isRegularFile(file)) throw new IllegalStateException("there is no file " + path);
        return file;
    }

    /** The file boxes of every frame. A page may hide the box behind its own button, so hidden ones count too. */
    static List<Locator> fileBoxes(Page page) {
        List<Locator> boxes = new ArrayList<>();
        for (Frame f : page.frames())
            try {
                boxes.addAll(f.locator("input[type=file]").all());
            } catch (PlaywrightException e) { // a frame that is being replaced
            }
        return boxes;
    }

    static void choose(Page page, Path file, Person person) {
        List<Locator> boxes = fileBoxes(page);
        if (boxes.size() != 1) throw new IllegalStateException(boxes.isEmpty() ? "the page has no box for a file"
                : "the page has " + boxes.size() + " boxes for a file");
        boxes.get(0).setInputFiles(file);
        person.log("   file chosen: " + file.getFileName());
    }

    /** Puts the file in the page's file box and presses the button that sends it, until the page is done with. */
    static void send(Page page, Path file, String button, Person person) throws Exception {
        settle(page, working(page));
        choose(page, file, person);
        if (!press(page, button, "", "", true, person, new ArrayList<>()))
            throw new IllegalStateException("the page did not show that it took the file after " + button);
    }

    static Person person() {
        return new Person() {
            public void log(String line) { HybridAgent.ui.log(line); }
            public String ask(String question) throws Exception { return HybridAgent.ui.ask(question); }
        };
    }

    /**
     * The step "upload": the Forms button named by "from" is clicked, or with none the cursor leaves the field, Forms
     * opens its upload page, the file named by "value" is sent
     * with the page's "button" (Submit unless the step names another), and Forms must then show the file's name. Only a
     * page that opens now is used, never a tab left over from earlier.
     */
    static void upload(JsonObject step) throws Exception {
        Set<String> earlier = noted; // what was open before the step that made Forms open its page, when one did
        noted = null;
        expected = "";
        Path file = file(HybridAgent.str(step, "value"));
        String button = HybridAgent.str(step, "button").isEmpty() ? "Submit" : HybridAgent.str(step, "button");
        String port = "http://localhost:" + OpenForms.BROWSER_PORT, answer = HybridAgent.str(step, "answer");
        try (Playwright playwright = Playwright.create()) {
            BrowserContext context;
            try {
                context = playwright.chromium().connectOverCDP(port).contexts().get(0);
            } catch (PlaywrightException e) {
                throw new IllegalStateException("the browser that opened Forms is not listening on " + port + ". Open Forms from this page.");
            }
            Map<Page, String> before = new HashMap<>();
            context.pages().forEach(p -> {
                if (earlier == null || earlier.contains(p.url())) before.put(p, p.url());
            });
            String host = host();
            // Pages already open in other browsers are not this one.
            Set<String> seen = new HashSet<>(earlier != null ? earlier : elsewhere(host));
            Assistant.front();
            String from = HybridAgent.str(step, "from");
            if (boxButton(HybridAgent.await(), answer) != null) HybridAgent.ui.log("   Forms has opened the page already");
            else if (from.isEmpty()) Assistant.press("Tab"); // Forms opens its page as the cursor leaves the field
            else {
                // Forms can show the button only once the cursor has left the field that asks for it.
                if (HybridAgent.button(HybridAgent.snapshot(), from) == null) {
                    Assistant.press("Tab");
                    HybridAgent.await();
                }
                HybridAgent.click(from);
            }
            HybridAgent.ui.log("   waiting for the upload page");
            Page web = null;
            for (long end = System.currentTimeMillis() + 120_000; web == null; ) {
                if (Assistant.stop) throw new IllegalStateException("stopped by the user");
                if (System.currentTimeMillis() > end) throw new IllegalStateException("no upload page opened in the browser on "
                        + port + ". It may have opened in another browser: Forms has to be opened from this page.");
                Thread.sleep(1000);
                FormsSnapshot now = HybridAgent.agent.snapshot().orElse(null);
                String said = now == null ? null : HybridAgent.popup(now);
                // Forms can ask how the upload went as soon as it opens the page: that one is answered afterwards.
                if (said != null && !processing(said) && boxButton(now, answer) == null)
                    throw new IllegalStateException("Forms reported: " + said);
                if (!context.pages().isEmpty()) context.pages().get(0).waitForTimeout(200);
                Page opened = opened(context, before);
                if (opened != null && !fileBoxes(opened).isEmpty()) web = opened;
                // Forms hands its link to the computer's default browser, which can be the person's own.
                if (web == null) for (String address : elsewhere(host)) {
                    if (web != null || !seen.add(address)) continue;
                    HybridAgent.ui.log("   the page opened in another browser; opening it in the assistant's");
                    web = brought(context, address, host);
                }
            }
            web.bringToFront();
            HybridAgent.how.add("upload page opened");
            try {
                send(web, file, button, person());
            } catch (Exception e) {
                picture(web);
                throw new IllegalStateException(e.getMessage() + " The upload page is left open: finish or cancel it before resuming.");
            }
            picture(web);
            HybridAgent.how.add("file sent on the web page");
        }
        if (!answer.isEmpty()) { // only now: the page has taken the file
            Assistant.front();
            Element press = boxButton(HybridAgent.snapshot(), answer);
            if (press != null) {
                HybridAgent.ui.log("   answering " + answer + " in Forms");
                HybridAgent.clickAt(press);
                HybridAgent.await();
            }
        }
        shown(file.getFileName().toString());
    }

    static Set<String> noted;
    static String expected = ""; // the answer the upload step that comes next will give

    static String host() {
        return Verified.host(com.centroid.testautomation.core.config.ConfigManager.getInstance().get("app.base.url", ""));
    }

    /** The addresses open now, in the assistant's browser and in others. */
    static void note(JsonObject next) {
        Set<String> open = new HashSet<>(elsewhere(host()));
        try (Playwright playwright = Playwright.create()) {
            playwright.chromium().connectOverCDP("http://localhost:" + OpenForms.BROWSER_PORT).contexts().get(0).pages()
                    .forEach(p -> open.add(p.url()));
        } catch (PlaywrightException e) {
            // the upload step says that the browser is not there
        }
        noted = open;
        expected = HybridAgent.str(next, "answer");
    }

    /** Whether the step is an upload that answers a Forms question. */
    static boolean answers(JsonObject step) {
        return step != null && HybridAgent.str(step, "op").equals("upload") && !HybridAgent.str(step, "answer").isEmpty();
    }

    /** Whether Forms is asking the question that the upload step coming next answers. */
    static boolean awaited(FormsSnapshot s) {
        return boxButton(s, expected) != null;
    }

    /**
     * Whether Forms shows the file's name. In a table only the cursor's row counts: an earlier record can hold a file of
     * the same name.
     */
    static boolean showsName(FormsSnapshot s, String name) {
        Element cursor = s.elements().stream().filter(e -> e.focused() && e.kind().equals("FIELD")).findFirst().orElse(null);
        return s.elements().stream().filter(e -> e.text().contains(name)).anyMatch(e -> {
            boolean table = e.kind().equals("FIELD") && s.elements().stream().filter(o -> o.kind().equals("FIELD")
                    && o.window().equals(e.window()) && HybridAgent.norm(o.label()).equals(HybridAgent.norm(e.label()))).count() > 1;
            return !table || cursor != null && cursor.window().equals(e.window()) && Math.abs(cursor.y() - e.y()) <= 4;
        });
    }

    /** The button of this name on a question Forms shows, or null. */
    static Element boxButton(FormsSnapshot s, String name) {
        return name.isEmpty() ? null : s.elements().stream().filter(e -> e.window().equals("Forms main frame")
                && e.kind().equals("BUTTON") && e.enabled() && HybridAgent.norm(e.label()).equals(HybridAgent.norm(name)))
                .findFirst().orElse(null);
    }

    /**
     * The addresses on this host that the front windows of other Chrome and Edge browsers show: only their address bar is
     * read, never the page. macOS only; elsewhere none, and the page has to open in the assistant's browser.
     */
    static List<String> elsewhere(String host) {
        if (host.isEmpty() || !System.getProperty("os.name").toLowerCase().contains("mac")) return List.of();
        String script = """
                function run(argv) {
                    const found = [], events = Application('System Events');
                    for (const name of ['Google Chrome', 'Microsoft Edge']) {
                        for (const process of events.processes.whose({name: name})()) {
                            const queue = [];
                            try { queue.push([process.windows[0], 0]); } catch (e) { continue; }
                            for (let seen = 0; queue.length && seen < 400; seen++) {
                                const [element, depth] = queue.shift();
                                let role = '';
                                try { role = element.role(); } catch (e) { continue; }
                                if (role === 'AXTextField') {
                                    const value = String(element.value());
                                    if (value.replace(/^https?:\\/\\//, '').startsWith(argv[0] + '/')) found.push(value);
                                } else if (role !== 'AXWebArea' && depth < 9) {
                                    try { element.uiElements().forEach(child => queue.push([child, depth + 1])); } catch (e) {}
                                }
                            }
                        }
                    }
                    return found.join('\\n');
                }
                """;
        try {
            Process p = new ProcessBuilder("osascript", "-l", "JavaScript", "-e", script, host).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroy();
                return List.of();
            }
            return new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).toList();
        } catch (java.io.IOException e) {
            return List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    /**
     * The address to try in the assistant's browser, the one it names on the same host first: a sign-in page carries the
     * page that was asked for. A browser shows an address without its "https://".
     */
    static List<String> addresses(String shown, String host) {
        String full = shown.startsWith("http") ? shown : "https://" + shown;
        List<String> out = new ArrayList<>();
        int query = full.indexOf('?');
        if (query > 0) for (String part : full.substring(query + 1).split("&")) {
            String value = part.substring(part.indexOf('=') + 1);
            try {
                value = java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (value.startsWith("http") && Verified.host(value).equals(host)) out.add(value);
        }
        out.add(full);
        return out;
    }

    /** That page in a tab of the assistant's browser, when it has a file box there; else null and the tab is closed. */
    static Page brought(BrowserContext context, String shown, String host) {
        for (String address : addresses(shown, host)) {
            Page page = context.newPage();
            try {
                page.navigate(address);
                for (int i = 0; i < 20; i++) {
                    if (!fileBoxes(page).isEmpty()) return page;
                    page.waitForTimeout(500);
                }
            } catch (PlaywrightException e) {
                // not a page that can be opened: the next address, if any
            }
            page.close();
        }
        return null;
    }

    /** Back in Forms: a question it asks is left to the person, then some window has to show the file's name. */
    static void shown(String name) throws Exception {
        HybridAgent.ui.log("   back to Forms");
        Assistant.front();
        String answered = null;
        boolean looked = false;
        long since = System.currentTimeMillis();
        for (long end = System.currentTimeMillis() + 60_000; ; Thread.sleep(1000)) {
            FormsSnapshot s = HybridAgent.snapshot();
            String said = HybridAgent.popup(s);
            if (said != null && !processing(said)) {
                if (said.equals(answered)) continue;
                choose(person(), "Forms asks: " + said + "\nAnswer it in Forms, then carry on, or stop.", List.of(DONE, STOP), said);
                answered = said;
                end = System.currentTimeMillis() + 60_000;
            } else if (showsName(s, name)) {
                HybridAgent.how.add(name + " read back in Forms");
                return;
            } else if (!looked && System.currentTimeMillis() - since > 8_000) { // it can be on another tab of the window
                looked = true;
                String front = HybridAgent.front(s);
                for (String line : HybridAgent.agent.tabs()) {
                    String[] tab = line.split("\t");
                    if (tab.length < 3 || !tab[1].equals(front) || !HybridAgent.agent.tab(front, tab[2]).ok()) continue;
                    HybridAgent.await();
                    if (showsName(HybridAgent.snapshot(), name)) {
                        HybridAgent.how.add(name + " read back in Forms on the tab " + tab[2]);
                        return;
                    }
                }
            }
            if (System.currentTimeMillis() > end) throw new IllegalStateException(
                    "the page took the file, but no Forms window shows " + name + ". Check the attachment before going on.");
        }
    }

    // ---- from Forms to the page and back ----

    /** The row of a grid whose column holds this value, counted from 1. */
    static int gridRow(FormsSnapshot s, String column, String value) {
        for (int row = 1; ; row++) {
            Element e = HybridAgent.field(s, column, row);
            if (e == null) throw new IllegalStateException("no row on screen has " + column + " " + value);
            if (e.text().trim().equals(value)) return row;
        }
    }

    static boolean processing(String said) {
        return said != null && said.toLowerCase().matches("(?s).*(processing|please wait).*");
    }

    /** The tab that is new, or has gone to another address, since the addresses were noted; null when none is ready. */
    static Page opened(BrowserContext context, Map<Page, String> before) {
        for (Page p : context.pages())
            if (!p.isClosed() && !p.url().equals(before.get(p)) && !p.url().equals("about:blank") && ready(p)) return p;
        return null;
    }

    /** Clicks a Forms button that only shows a web page, waits for the page and takes its picture. */
    static void view(String button, boolean close) throws Exception {
        try (Playwright playwright = Playwright.create()) {
            BrowserContext context = playwright.chromium().connectOverCDP("http://localhost:" + OpenForms.BROWSER_PORT).contexts().get(0);
            Map<Page, String> before = new HashMap<>();
            context.pages().forEach(p -> before.put(p, p.url()));
            HybridAgent.click(button);
            HybridAgent.ui.log("   " + button + " clicked; waiting for its web page");
            Page web = null;
            for (long end = System.currentTimeMillis() + 120_000; web == null; ) {
                if (Assistant.stop) throw new IllegalStateException("stopped by the user");
                if (System.currentTimeMillis() > end) throw new IllegalStateException(
                        "no web page opened in the assistant's browser. It may have opened in another browser.");
                Thread.sleep(1000);
                if (!context.pages().isEmpty()) context.pages().get(0).waitForTimeout(200);
                web = opened(context, before);
            }
            web.waitForLoadState();
            picture(web);
            HybridAgent.how.add("web page opened");
            if (close) web.close();
        }
    }

    /**
     * Runs the step: "button" opens the page, "expand" unfolds it, "value" says what to do there, and "then" what the
     * skill always does after that (for example "click Finish").
     * "field" (with "tab") is where the cursor goes first, on row "line", or on the row whose "rowBy" column holds
     * "at"; with no "field" the button is simply clicked.
     */
    static void run(JsonObject step) throws Exception {
        String field = HybridAgent.str(step, "field"), at = HybridAgent.str(step, "at"), button = HybridAgent.str(step, "button");
        List<Action> wanted = plan(HybridAgent.str(step, "value"), HybridAgent.str(step, "then"));
        Assistant.front();
        Element cursor = null;
        String about = "";
        if (!field.isEmpty()) {
            HybridAgent.showTab(HybridAgent.str(step, "tab"), field, 1);
            FormsSnapshot s = HybridAgent.snapshot();
            HybridAgent.check(s);
            int row = at.isEmpty() ? Math.max(HybridAgent.line(step), 1) : gridRow(s, HybridAgent.str(step, "rowBy"), at);
            cursor = HybridAgent.field(s, field, row);
            if (cursor == null || cursor.text().isBlank()) throw new IllegalStateException("there is no " + field + " on row " + row);
            about = " for " + cursor.text().trim() + (at.isEmpty() ? " on row " + row : " on line " + at);
        }
        HybridAgent.ui.log("   " + button + about);
        String port = "http://localhost:" + OpenForms.BROWSER_PORT;
        try (Playwright playwright = Playwright.create()) {
            Browser browser; // closing Playwright only lets go of this browser; its tabs stay
            try {
                browser = playwright.chromium().connectOverCDP(port);
            } catch (PlaywrightException e) {
                throw new IllegalStateException("the browser that opened Forms is not listening on " + port + ". Open Forms from this page.");
            }
            BrowserContext context = browser.contexts().get(0);
            if (cursor != null) {
                HybridAgent.clickAt(cursor);
                HybridAgent.await();
            }
            Map<Page, String> before = new HashMap<>();
            context.pages().forEach(p -> before.put(p, p.url()));
            Page web = null;
            HybridAgent.click(button);
            HybridAgent.ui.log("   " + button + " clicked; waiting for its web page");
            for (long end = System.currentTimeMillis() + 120_000; web == null; ) {
                if (Assistant.stop) throw new IllegalStateException("stopped by the user");
                if (System.currentTimeMillis() > end) throw new IllegalStateException("no web page opened in the browser on "
                        + port + ". It may have opened in another browser.");
                Thread.sleep(1000);
                String said = HybridAgent.agent.snapshot().map(HybridAgent::popup).orElse(null);
                if (said != null && !processing(said)) throw new IllegalStateException("Forms reported: " + said);
                if (!context.pages().isEmpty()) context.pages().get(0).waitForTimeout(200); // Playwright hears of new tabs only while called
                web = opened(context, before);
            }
            web.waitForLoadState();
            web.bringToFront();
            HybridAgent.how.add("web page opened");
            List<String> ticked;
            try {
                ticked = work(web, wanted, HybridAgent.str(step, "expand"),
                        HybridAgent.str(step, "answer"), new Person() {
                    public void log(String line) { HybridAgent.ui.log(line); }
                    public String ask(String question) throws Exception { return HybridAgent.ui.ask(question); }
                });
                HybridAgent.how.add("done on the web page");
            } catch (Exception e) {
                picture(web);
                throw new IllegalStateException(e.getMessage() + " The web page is left open: finish or cancel it before resuming.");
            }
            back(field, ticked);
        }
    }

    static void picture(Page page) {
        try {
            Shots.keep(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(page.screenshot())), null, "the web page");
        } catch (Exception e) {
            HybridAgent.ui.log("   no picture of the page: " + e.getMessage());
        }
    }

    /** Waits for Forms to take the page's result in, then looks for each ticked name down the cursor's column. */
    static void back(String field, List<String> ticked) throws Exception {
        HybridAgent.ui.log("   back to Forms");
        Assistant.front();
        for (long end = System.currentTimeMillis() + 120_000; processing(HybridAgent.popup(HybridAgent.snapshot())); Thread.sleep(1000))
            if (System.currentTimeMillis() > end) throw new IllegalStateException("Forms is still processing what the page sent");
        List<String> missing = new ArrayList<>(ticked);
        boolean full = false;
        for (long end = System.currentTimeMillis() + 30_000; ; ) {
            FormsSnapshot s = HybridAgent.defaulted();
            HybridAgent.check(s);
            if (field.isEmpty()) return;
            Set<String> shown = new HashSet<>();
            Element e;
            int n = 1;
            for (; (e = HybridAgent.field(s, field, n)) != null; n++) shown.add(e.text().trim().toLowerCase());
            full = n > 1 && !shown.contains("");
            missing.removeIf(name -> shown.contains(name.toLowerCase()));
            if (missing.isEmpty() || System.currentTimeMillis() > end) break;
        }
        if (missing.size() < ticked.size()) HybridAgent.how.add((ticked.size() - missing.size()) + " new rows read back by agent");
        if (missing.isEmpty()) return;
        // A grid shows a few rows; what is below them cannot be read without scrolling.
        if (full) HybridAgent.ui.log("   not on the rows on screen, scroll the grid to check: " + String.join(", ", missing));
        else throw new IllegalStateException("Forms does not show " + String.join(", ", missing));
    }
}
