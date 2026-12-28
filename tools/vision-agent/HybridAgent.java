import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.FormsSnapshot.Element;
import com.centroid.testautomation.core.forms.PopListChooser;
import com.centroid.testautomation.core.forms.SelectLines;
import com.centroid.testautomation.core.forms.StatusBarMessage;
import com.google.gson.*;
import java.awt.*;
import java.awt.event.InputEvent;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;

/**
 * Forms agent first, vision second. The model plans once; the Java Forms agent finds, fills and checks every field;
 * the model looks at the screen only when a step fails, and then either corrects it or tells the person what to do.
 * No OCR. Screen, mouse, keyboard, model and progress window come from VisionAgent.java, which is unchanged.
 *
 * <p>Run from the project root after "mvn compile":
 * java -cp "target/classes:src/test/resources:target/lib/*" tools/vision-agent/HybridAgent.java --pid N [--no-save] [--no-approve] [--yes-save] [--dry-run] task.txt
 * With --plan the file is the JSON that AgentGui.java writes, and the model does no planning.
 */
public class HybridAgent {
    static final FormsAgentClient agent = FormsAgentClient.getInstance();
    static final int MAX_STEPS = 60, MAX_FIXES = 2;
    static VisionAgent.Progress ui;
    static Rectangle forms; // the Forms window on screen, from the agent
    static boolean noSave, noApprove, yesSave, approved, ready; // ready: the task file already holds the steps (--plan)
    static int modelReviews;
    static final List<String> how = new ArrayList<>(), report = new ArrayList<>(); // who did what: this step, all steps
    static boolean vision; // the model had to look at the screen for this step
    static String skill = "requisitions", record = "requisition", numberField = "Number"; // from the plan

    static final String OPS = """
            Each step is one object:
            {"op":"open","name":"function name"}                open a form from the Navigator by its function name
            {"op":"set","field":"label","line":0,"value":"..."} fill a field; line is the row number for a table, 0 for a single field
            {"op":"click","target":"button label or description"}
            {"op":"key","key":"e.g. Tab, F4, Ctrl+L"}
            {"op":"menu","path":"File>Switch Responsibility"}
            {"op":"read","field":"label"}
            {"op":"save"}                                        save the record (never a key or click step)
            {"op":"approve"}                                     click Approve and accept the approval window
            "set" already moves to the field, types, leaves it with Tab and checks the value, so add no click or key steps for that.""";

    static final Set<String> known = new HashSet<>(); // the windows of the forms being filled; any other is Forms objecting
    static boolean typed; // this step has typed its value
    static final List<JsonObject> entered = new ArrayList<>(); // values set since the last save, for the check by eye
    static final Map<String, String> captured = new HashMap<>(); // numbers one transaction hands to the next
    static int failures;

    /** Forms reported an error, in a message box or on the status bar: no other way of typing will help. */
    static final class Refused extends Exception {
        Refused(String said) { super(said); }
    }
    static final Map<Integer, String> statusRead = new HashMap<>(); // the status line as read, by its pixels

    /** A step that could not be done or did not check out. */
    static final class Problem extends Exception {
        Problem(String message) { super(message); }
    }

    public static void main(String[] args) throws Exception {
        Path home = Path.of("tools/vision-agent"), task = null;
        boolean dry = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--pid" -> VisionAgent.pid = args[++i];
                case "--model" -> VisionAgent.model = args[++i];
                case "--no-save" -> noSave = true;
                case "--no-approve" -> noApprove = true;
                case "--yes-save" -> yesSave = true; // the person has already agreed to the save
                case "--dry-run" -> dry = true;
                case "--plan" -> ready = true; // the task file is JSON {"goal", "steps"}; answers come on standard input
                default -> task = Path.of(args[i]);
            }
        }
        if (VisionAgent.pid == null || task == null) throw new IllegalArgumentException("usage: --pid <forms pid> [--no-save] [--no-approve] [--yes-save] [--dry-run] <task file>");
        // The program that started this one shows each line as it happens, so nothing may sit in a buffer.
        if (ready) System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, java.nio.charset.StandardCharsets.UTF_8));
        System.setProperty("forms.agent.pid", VisionAgent.pid); // the agent must use this Forms client, not another open one
        long begun = System.currentTimeMillis();
        int[] b = agent.windowBounds().orElseThrow(() -> new IllegalStateException("the Forms agent did not report the Forms window"));
        forms = new Rectangle(b[0], b[1], b[2], b[3]);
        VisionAgent.win = new Rectangle(forms);
        VisionAgent.out = Path.of(".ta-profile/vision-runs", "hybrid-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(VisionAgent.out);
        VisionAgent.robot = new Robot();
        ui = VisionAgent.progress = new VisionAgent.Progress();
        // Beside Forms when there is room, else over the empty right part of it, which screenshots then leave out.
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        int x = Math.min(forms.x + forms.width + 6, screen.width - 420);
        javax.swing.SwingUtilities.invokeAndWait(() -> ui.frame.setBounds(x, forms.y, screen.width - x, forms.height));
        VisionAgent.win.width = Math.min(forms.width, x - forms.x);
        ui.log("Forms window " + forms.width + "x" + forms.height + " at " + forms.x + "," + forms.y);
        if (ready) listen();
        try {
            ui.log("Bringing the Forms window to the front");
            VisionAgent.front(); // the Forms window comes forward before anything is read or typed, check-only runs too
            run(Files.readString(task), home, dry);
        } catch (Exception e) {
            ui.log("STOPPED: " + e.getMessage());
        }
        long total = System.currentTimeMillis() - begun;
        ui.log("Time: %.0f s in total, %d model reviews".formatted(total / 1000.0, modelReviews));
        VisionAgent.spent.forEach((what, ms) -> ui.log("   %s: %.0f s".formatted(what, ms / 1000.0)));
        ui.status("Finished. Log: " + VisionAgent.out);
        if (!dry) Thread.sleep(8_000);
        System.exit(0);
    }

    /** Lines from the program that started this one (AgentGui) answer questions; "stop" stops the run. */
    static void listen() {
        Thread reader = new Thread(() -> new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).lines().forEach(line -> {
            if (line.equals("stop")) VisionAgent.stop = true;
            ui.answers.offer(line);
        }));
        reader.setDaemon(true);
        reader.start();
    }

    static void run(String goal, Path home, boolean dry) throws Exception {
        JsonObject given = ready ? JsonParser.parseString(goal).getAsJsonObject() : null;
        if (ready) {
            goal = str(given, "goal");
            skill = str(given, "skill");
            record = str(given, "record");
            numberField = str(given, "number");
        } else ui.status("Planning with " + VisionAgent.model);
        // The general Forms skill, then the one for this transaction if there is one.
        Path own = home.resolve("skills/" + skill + ".md");
        String skills = Files.readString(home.resolve("skills/forms.md")) + (Files.exists(own) ? "\n" + Files.readString(own) : "");
        ui.log("Task: " + skill + " | " + (dry ? "check only" : noSave ? "fill, do not save" : noApprove ? "fill and save" : "fill, save and approve"));
        ui.log("Request: " + goal);
        JsonObject planned = ready ? given : VisionAgent.json(VisionAgent.chat(
                "You turn a user's instruction into the steps a program carries out in an Oracle Forms window.\n\n" + OPS + "\n\nForms knowledge:\n" + skills,
                "Instruction:\n" + goal + "\nWhat is open now:\n" + view(snapshot(), false)
                        + "\nUse these field labels where they apply. Reply with ONLY JSON {\"steps\":[...]}.", null, true));
        if (planned.has("vars")) planned.getAsJsonObject("vars").asMap().forEach((k, v) -> captured.put(k, v.getAsString()));
        Deque<JsonObject> todo = new ArrayDeque<>();
        planned.getAsJsonArray("steps").forEach(s -> todo.add(s.getAsJsonObject()));
        List<String> labels = new ArrayList<>();
        todo.forEach(s -> labels.add(describe(s)));
        ui.plan(labels);
        if (dry) {
            for (JsonObject s : todo) if (str(s, "op").equals("open")) {
                ui.log("Opening " + str(s, "name"));
                open(str(s, "name"), str(s, "name")); // the fields can only be looked for on the open form
                ui.log("   " + str(s, "name") + " is open  <" + String.join("; ", how) + ">");
                ui.log("FIELDS " + fields(snapshot()));
            } else if (str(s, "op").equals("set")) {
                FormsSnapshot now = snapshot();
                Element e = field(now, str(s, "field"), line(s));
                ui.log("   " + describe(s) + " -> " + (e == null ? "not in the current view" : FormsSnapshot.baseLabel(e.label()) + " in window " + e.window() + " at " + e.x() + "," + e.y()));
            }
            if (todo.isEmpty()) { // no steps: read the form the person has in front, to draft a skill from it
                FormsSnapshot now = snapshot();
                String front = front(now);
                if (front.isEmpty() || front.startsWith("Navigator")) throw new IllegalStateException("no form is open. Open it in Forms first.");
                ui.log("WINDOW " + front);
                ui.log("FIELDS " + fields(now));
            }
            return;
        }

        String open = popup(snapshot());
        if (open != null) {
            JsonObject first = todo.peek();
            failed(first, "Forms already shows a message: " + open + ". Close it in Forms, then resume.");
            todo.clear();
        }
        String task = goal;
        int limit = Math.max(MAX_STEPS, 2 * todo.size()); // long forms plan more steps; the rest is room for corrections
        int planStep = 0, fixes = 0, fixQueue = 0;
        JsonObject lastSet = null; // Forms can raise its error after the step that caused it has been reported ok
        for (int n = 1; !todo.isEmpty() && !VisionAgent.stop; n++) {
            if (n > limit) throw new IllegalStateException("reached " + limit + " steps");
            JsonObject step = todo.poll();
            if (fixQueue > 0) fixQueue--;
            else {
                planStep++;
                fixes = 0;
            }
            ui.step(planStep);
            ui.status(describe(step));
            long since = System.currentTimeMillis();
            how.clear();
            vision = false;
            long waited = VisionAgent.spent.getOrDefault("waiting for Forms", 0L);
            ui.log("Step " + n + ": " + describe(step));
            typed = false;
            boolean sets = str(step, "op").equals("set");
            try {
                if (!perform(step)) break;
                if (str(step, "op").equals("open") && planStep == 1) blank();
                if (sets) lastSet = step;
                else known.addAll(windows(snapshot())); // what a click or a menu opened on purpose belongs to the run
                // A click or a key may open a box on purpose; everything else must leave no error behind.
                if (!str(step, "op").matches("click|key|menu|read|wait|selectall|ask") && how.stream().noneMatch(h -> h.startsWith("already"))) {
                    check(snapshot());
                    checkStatus();
                }
                mark(n + ". " + describe(step) + "   ok, %.1f s, %.1f s waiting for Forms".formatted((System.currentTimeMillis() - since) / 1000.0,
                        (VisionAgent.spent.getOrDefault("waiting for Forms", 0L) - waited) / 1000.0), fixQueue > 0 || fixes > 0);
            } catch (Refused r) {
                refused(!typed && lastSet != null ? lastSet : step, r.getMessage());
                break;
            } catch (Problem p) {
                String unexpected = strange(snapshot());
                if (unexpected == null) unexpected = statusError();
                if (unexpected != null) {
                    refused(!typed && lastSet != null ? lastSet : step, unexpected);
                    break;
                }
                mark(n + ". " + describe(step) + "   FAILED: " + p.getMessage() + ", %.1f s".formatted((System.currentTimeMillis() - since) / 1000.0), fixQueue > 0 || fixes > 0);
                // A save or an approval is never tried a second time.
                if (str(step, "op").matches("save|approve")) {
                    failed(step, p.getMessage());
                    break;
                }
                List<JsonObject> fix = review(task, step, p.getMessage(), todo, ++fixes > MAX_FIXES);
                if (fix == null) break;
                for (int i = fix.size() - 1; i >= 0; i--) todo.addFirst(fix.get(i));
                fixQueue += fix.size();
            } catch (Exception x) { // anything else that ends a step, reported the same way
                failed(step, x.getMessage());
                break;
            }
        }
        if (failures == 0 && todo.isEmpty() && lastSet != null && !VisionAgent.stop) {
            Thread.sleep(1500); // the last value's error can take a moment to appear
            String unexpected = strange(await());
            if (unexpected == null) unexpected = statusError();
            if (unexpected != null) refused(lastSet, unexpected);
        }
        ui.log(VisionAgent.stop ? "Stopped by the user." : failures > 0 ? "Run failed." : todo.isEmpty() ? "All steps done." : "Run ended early.");
        ui.log("Who did each step (planning was the model):");
        report.forEach(ui::log);
    }

    static void mark(String line, boolean corrected) {
        String who = (vision ? "[AGENT + VISION]" : "[AGENT]") + (corrected ? " (on vision's correction)" : "");
        String entry = who + " " + line + (how.isEmpty() ? "" : "  <" + String.join("; ", how) + ">");
        ui.log(entry);
        report.add(entry);
    }

    // ---- steps, done through the Forms agent ----

    /** False ends the run. */
    static boolean perform(JsonObject given) throws Exception {
        JsonObject step = given.deepCopy(); // {name} in any of its texts stands for a value read, asked or entered earlier
        for (var part : step.entrySet())
            if (part.getValue().isJsonPrimitive() && part.getValue().getAsJsonPrimitive().isString())
                part.setValue(new JsonPrimitive(filled(part.getValue().getAsString())));
        String op = str(step, "op"), target = str(step, "target"), key = str(step, "key");
        // Saving and approving are guarded, however the step was written.
        if (op.equals("key") && key.replace(" ", "").equalsIgnoreCase("Ctrl+S") || op.equals("click") && norm(target).equals("save")
                || op.equals("menu") && str(step, "path").toLowerCase().contains("save")) op = "save";
        if (op.equals("click") && norm(target).startsWith("approve")) op = "approve";
        if (noSave && (op.equals("save") || op.equals("approve"))) {
            lookOver();
            ui.log("Stopping before " + op + " (--no-save). Check the form.");
            return false;
        }
        if (noApprove && op.equals("approve")) {
            ui.log("Stopping before approve (--no-approve).");
            return false;
        }
        switch (op) {
            case "open" -> open(str(step, "name"), str(step, "window").isEmpty() ? str(step, "name") : str(step, "window"));
            case "set" -> {
                set(str(step, "field"), line(step), str(step, "value"));
                entered.add(step);
            }
            case "wait" -> Thread.sleep(1000L * Integer.parseInt(str(step, "seconds")));
            case "selectall" -> {
                SelectLines.all(str(step, "window"));
                how.add("all lines ticked by agent");
                await();
            }
            case "click" -> click(target);
            case "key" -> {
                VisionAgent.press(key);
                await();
            }
            case "menu" -> {
                var r = agent.menu(str(step, "path").replace(">", " > "));
                if (!r.ok()) throw new Problem("menu: " + r.why());
                await();
            }
            case "read" -> {
                String as = str(step, "as");
                Element e = field(snapshot(), str(step, "field"), line(step));
                // A number handed on may belong to a window that is still opening.
                for (long end = System.currentTimeMillis() + 20_000; !as.isEmpty() && (e == null || e.text().isBlank())
                        && System.currentTimeMillis() < end; ) e = field(await(), str(step, "field"), line(step));
                if (e == null) throw new Problem("no field " + str(step, "field"));
                if (!as.isEmpty()) {
                    if (e.text().isBlank()) throw new Problem(str(step, "field") + " is empty");
                    captured.put(as, e.text().trim());
                }
                ui.log("   " + str(step, "field") + " = \"" + e.text() + "\"");
            }
            case "ask" -> { // a value the person gives during the run, or a part they do by hand
                String answer = ui.ask(str(step, "question") + " (type stop to end the run)").trim();
                if (answer.equalsIgnoreCase("stop")) throw new IllegalStateException("stopped at: " + str(step, "question"));
                if (!str(step, "as").isEmpty()) captured.put(str(step, "as"), answer);
                VisionAgent.front();
                await();
            }
            case "save" -> {
                if (!str(step, "number").isEmpty()) numberField = str(step, "number");
                if (!str(step, "record").isEmpty()) record = str(step, "record");
                save();
            }
            case "approve" -> {
                if (str(step, "again").equals("true")) approved = false; // another record of the flow
                if (!str(step, "number").isEmpty()) numberField = str(step, "number");
                if (!str(step, "record").isEmpty()) record = str(step, "record");
                approve();
            }
            default -> throw new Problem("unknown step " + op);
        }
        return true;
    }

    /** "{requisition_number}" becomes the number an earlier step read. */
    static String filled(String value) throws Problem {
        for (var c : captured.entrySet()) value = value.replace("{" + c.getKey() + "}", c.getValue());
        if (value.matches(".*\\{\\w+\\}.*")) throw new Problem("no number was read for " + value);
        return value;
    }

    static final String SAVE_QUESTION = "Forms asks whether to save the changes on the form that was open. "
            + "Answer it in Forms (Yes saves that record, No discards it), then resume.";

    static void open(String name, String expected) throws Exception {
        FormsSnapshot s = snapshot();
        if (!skill.equals("new") && asksToSave(s)) throw new IllegalStateException(SAVE_QUESTION);
        String front = front(s), open = window(s, expected);
        if (open != null && open.equals(front)) {
            how.add("already open");
            return;
        }
        // Ctrl+L finds a function only in the Navigator; in another form it opens that field's list of values.
        if (!front.isEmpty() && !front.startsWith("Navigator") && field(s, "Find", 0) == null) {
            var shown = agent.menu("View > Show Navigator");
            if (!shown.ok()) throw new Problem("another form is in front and the Navigator could not be shown: " + shown.why());
            how.add("Navigator shown from the View menu");
            s = await();
        }
        if (field(s, "Find", 0) == null) VisionAgent.press("Ctrl+L");
        for (long end = System.currentTimeMillis() + 8000; field(s = await(), "Find", 0) == null; )
            if (System.currentTimeMillis() > end) throw new Problem("Ctrl+L did not open a window with a Find box");
        // The box holds %: the name replaces it, so that the filter is the name alone.
        Element find = clear(s, "Find", 0);
        var r = agent.type(find.window(), find.label(), ordinal(snapshot(), find), name);
        if (!r.ok()) throw new Problem("typing the function name: " + r.why());
        how.add("Ctrl+L by keyboard, name typed by agent over the %");
        if (formOpens(expected)) return; // Forms opens it by itself when one function matches
        click("Find");
        if (formOpens(expected)) return;
        s = snapshot();
        var row = s.selectedRow(find.window());
        if (row.isEmpty() || !row.get().label().trim().equalsIgnoreCase(name))
            throw new Problem("the function " + name + " is not the selected row of the list");
        click("OK");
        if (!formOpens(expected)) throw new Problem("the form " + name + " did not open");
    }

    static boolean formOpens(String name) throws Exception {
        for (long end = System.currentTimeMillis() + 4000; System.currentTimeMillis() < end; Thread.sleep(300)) {
            if (asksToSave(snapshot())) {
                // Saving or discarding another record is the person's decision, never the program's.
                if (!skill.equals("new")) throw new IllegalStateException(SAVE_QUESTION); // a run does not stop to ask
                String answer = ui.ask("Forms asks whether to save the changes on the form that was open. Answer it in Forms "
                        + "(Yes saves that record, No discards it), then type done. Type stop to end the run.").trim();
                if (!answer.equalsIgnoreCase("done")) throw new IllegalStateException("stopped at the save question; answer it in Forms");
                VisionAgent.front();
                await();
                end = System.currentTimeMillis() + 6000;
            }
            String w = window(snapshot(), name);
            if (w != null && w.equals(front(snapshot()))) {
                await();
                return true;
            }
        }
        return false;
    }

    /** The window in front; windows are listed front to back after the main frame. */
    static String front(FormsSnapshot s) {
        return s.windows().stream().filter(w -> !w.equals("Forms main frame")).findFirst().orElse("");
    }

    /** A form that already shows a saved record must not be typed over: the run would change that record. */
    static void blank() {
        Element number = field(snapshot(), numberField, 0);
        if (number != null && !number.text().isBlank())
            throw new IllegalStateException("the form already shows " + record + " " + number.text()
                    + ". Clear it (F8) or close it (F4) in Forms, then run again.");
    }

    /** Empties a field with End and Backspace (F5 leaves the % of a Find box) and returns it, with the cursor in it. */
    static Element clear(FormsSnapshot s, String name, int line) throws Exception {
        Element e = field(s, name, line);
        if (!e.focused()) {
            moveTo(s, e, name, line);
            e = field(snapshot(), name, line);
        }
        if (e == null || !e.focused()) throw new Problem("the cursor did not get into " + name);
        if (e.text().isEmpty()) return e;
        VisionAgent.press("End");
        for (int i = e.text().length(); i > 0; i--) VisionAgent.press("Back_Space");
        e = field(await(), name, line);
        if (e == null || !e.text().isEmpty()) throw new Problem("could not empty " + name);
        return e;
    }

    static void set(String name, int line, String value) throws Exception {
        VisionAgent.front(); // the agent reports no cursor while another program is in front
        FormsSnapshot s = snapshot();
        check(s);
        Element e = field(s, name, line);
        if (e == null) throw new Problem("no field '" + name + "'" + (line > 0 ? " on line " + line : "") + " in the open windows");
        // Forms keeps the cursor in a value it refused, so a field with the cursor is typed again.
        if (!e.focused() && (same(e.text(), value) || chosen(e.text(), value))) {
            how.add("already had the value");
            return;
        }
        if (!e.enabled()) throw new Problem("field " + e.label() + " is disabled");
        if (e.kind().equals("LIST")) { // a drop-down takes no End or Backspace: its items are cycled through
            PopListChooser.choose(e.window(), e.label(), value);
            typed = true;
            how.add("chosen from the list by agent");
            VisionAgent.press("Tab");
            check(await());
            return;
        }
        moveTo(s, e, name, line);
        s = snapshot();
        e = clear(s, name, line);
        s = snapshot();
        var r = agent.type(e.window(), e.label(), ordinal(s, e), value);
        if (!r.ok()) throw new Problem("the agent could not type: " + r.why());
        typed = true;
        how.add("typed by agent");
        Thread.sleep(250);
        VisionAgent.press("Tab"); // Forms validates on leaving the field
        s = await();
        check(s);
        Element after = field(s, name, line);
        if (after == null) return; // Tab moved to another tab page; the value left the view
        if (completed(after.text(), value)) how.add("Forms completed it to " + after.text());
        else if (!same(after.text(), value))
            throw new Problem(name + " shows \"" + after.text() + "\" instead of \"" + value + "\"");
        how.add("value read back by agent");
    }

    /** A date field can add a midnight time: 30-DEC-2026 is shown as 30-DEC-2026 00:00:00. */
    static boolean same(String shown, String wanted) {
        return shown.trim().replaceFirst(" 00:00:00$", "").equalsIgnoreCase(wanted.trim());
    }

    /** A list of values completes a partial entry: Santa Clara becomes SANTA CLARA-ERS. Never for numbers and dates. */
    static boolean completed(String shown, String wanted) {
        String s = shown.trim().toLowerCase(), w = wanted.trim().toLowerCase();
        return w.matches("[a-z].*") && s.length() > w.length() && s.startsWith(w) && !Character.isLetterOrDigit(s.charAt(w.length()));
    }

    /** A value a list of values completed on an earlier run: SANTA CLARA-ERS stands for Santa Clara. */
    static boolean chosen(String shown, String wanted) {
        return shown.equals(shown.toUpperCase()) && completed(shown, wanted) && shown.trim().charAt(wanted.trim().length()) == '-';
    }

    /**
     * Puts the cursor in the field. A single field gets a real click where the agent says it is. A table column is
     * reached with Tab along its row, because a column scrolled out of the table's view still looks visible to the agent.
     */
    static void moveTo(FormsSnapshot s, Element e, String name, int line) throws Exception {
        if (e.focused()) return;
        boolean column = s.elements().stream().anyMatch(o -> o.window().equals(e.window()) && o.y() != e.y()
                && Math.abs(o.x() - e.x()) < 5 && norm(o.label()).equals(norm(e.label())));
        if (!column) {
            if (!visible(s, e)) throw new Problem(name + " is outside its window");
            clickAt(e);
            how.add("clicked where the agent reports the field");
            await();
            return;
        }
        Element at = focused(s);
        boolean entered = at == null || !at.window().equals(e.window()) || Math.abs(at.y() - e.y()) >= 5;
        if (entered) {
            // The leftmost field of the row is never scrolled away.
            at = s.elements().stream().filter(o -> o.kind().equals("FIELD") && o.window().equals(e.window())
                    && Math.abs(o.y() - e.y()) < 5 && o.enabled() && !o.label().isBlank() && visible(s, o))
                    .min(Comparator.comparingInt(Element::x)).orElseThrow(() -> new Problem("no field of the row of " + name + " is visible"));
            clickAt(at);
            how.add("clicked " + FormsSnapshot.baseLabel(at.label()) + " to enter the row");
            await();
        }
        // A column scrolled off to the left reports a smaller x than the row's first field, yet Tab still leads to it.
        String key = entered || e.x() > at.x() ? "Tab" : "Shift+Tab";
        for (int i = 0; i < 14 && !VisionAgent.stop; i++) {
            FormsSnapshot here = snapshot();
            check(here); // no more keys once Forms has raised a window
            Element now = field(here, name, line);
            if (now != null && now.focused()) {
                how.add(key + " x" + i + " to reach the column, cursor checked by agent");
                return;
            }
            VisionAgent.press(key);
            await();
        }
        throw new Problem("could not reach " + name + " with " + key);
    }

    /** Button from the agent's view; only when it has none by that name, vision finds it on the screen. */
    static void click(String target) throws Exception {
        FormsSnapshot s = snapshot();
        List<Element> found = s.elements().stream().filter(e -> e.kind().equals("BUTTON") && e.enabled()
                && norm(e.label()).equals(norm(target)) && e.width() > 0).toList();
        if (!found.isEmpty()) {
            clickAt(found.getLast());
            how.add(target + " clicked where the agent reports it");
        } else {
            vision = true;
            if (!VisionAgent.click(target, 1, ui)) throw new Problem("neither the agent nor vision found " + target);
            how.add(target + " located by vision");
        }
        await();
    }

    static void save() throws Exception {
        typed = true; // an error from here on belongs to the save
        FormsSnapshot s = snapshot();
        StringBuilder values = new StringBuilder();
        s.elements().stream().filter(e -> e.kind().equals("FIELD") && !e.text().isBlank() && !e.label().isBlank())
                .forEach(e -> values.append("\n  ").append(FormsSnapshot.baseLabel(e.label())).append(" = ").append(e.text()));
        String answer = yesSave ? "yes" : ui.ask("About to save. Values the agent reads from the form:" + values + "\nType yes to save, anything else stops the run.");
        if (!answer.trim().equalsIgnoreCase("yes")) throw new IllegalStateException("not saved: " + answer);
        if (yesSave) ui.log("   saving without asking (--yes-save), values:" + values);
        List<String> differs = lookOver();
        if (!differs.isEmpty() && !ui.ask("Before saving, vision reads something else on screen:\n  " + String.join("\n  ", differs)
                + "\nIt can misread. Check the form, then type yes to save, anything else stops the run.").trim().equalsIgnoreCase("yes"))
            throw new IllegalStateException("not saved: check " + String.join("; ", differs));
        entered.clear();
        VisionAgent.press("Ctrl+S");
        Element number = null;
        for (long end = System.currentTimeMillis() + 10_000; System.currentTimeMillis() < end; ) {
            number = field(await(), numberField, 0);
            if (number == null || !number.text().isBlank()) break;
        }
        if (number != null && number.text().isBlank()) throw new Problem("saved, but the " + numberField + " field is still empty");
        if (number != null) ui.log("   saved, Number " + number.text());
    }

    /** The model's look at the filled form. It only reports; a value scrolled out of view is not judged. */
    static List<String> lookOver() {
        if (entered.isEmpty()) return List.of();
        try {
            ui.status("Vision is checking the form");
            List<String> differs = mismatches(VisionAgent.shot(800 + ++modelReviews), entered);
            ui.log("[VISION CHECK] " + (differs.isEmpty() ? "nothing on screen differs from what was entered" : String.join("; ", differs)));
            return differs;
        } catch (Exception e) {
            ui.log("[VISION CHECK] could not run: " + e.getMessage());
            return List.of();
        }
    }

    static List<String> mismatches(java.awt.image.BufferedImage screen, List<JsonObject> wanted) throws Exception {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < wanted.size(); i++) {
            JsonObject s = wanted.get(i);
            list.append('\n').append(i + 1).append(". ").append(str(s, "field")).append(line(s) > 0 ? " on line " + line(s) : "")
                    .append(" = ").append(str(s, "value"));
        }
        JsonObject r = VisionAgent.json(VisionAgent.chat("You operate as the checker of a filled Oracle Forms window.",
                "These values were entered:" + list + "\nRead each one in the screenshot. Reply with ONLY JSON "
                        + "{\"seen\":[{\"n\":number from the list,\"text\":\"what the field shows, exactly, or empty when you cannot see the field\"}]}.",
                screen, true));
        List<String> differs = new ArrayList<>();
        if (r.has("seen") && r.get("seen").isJsonArray()) for (JsonElement e : r.getAsJsonArray("seen")) {
            JsonObject one = e.getAsJsonObject();
            int n = one.has("n") ? one.get("n").getAsInt() - 1 : -1;
            String text = str(one, "text").strip();
            if (n < 0 || n >= wanted.size() || text.isEmpty() || sameValue(str(wanted.get(n), "value"), text)) continue;
            differs.add(str(wanted.get(n), "field") + ": entered " + str(wanted.get(n), "value") + ", screen reads " + text);
        }
        return differs;
    }

    /** Forms may change case, add decimals or complete a shortened name. */
    static boolean sameValue(String wanted, String shown) {
        try {
            return Double.parseDouble(wanted.replace(",", "")) == Double.parseDouble(shown.replace(",", ""));
        } catch (NumberFormatException e) {
            String a = wanted.toLowerCase().replaceAll("[^a-z0-9]", ""), b = shown.toLowerCase().replaceAll("[^a-z0-9]", "");
            return b.contains(a) || b.length() > 8 && a.startsWith(b); // a narrow field cuts a long value off
        }
    }

    static void approve() throws Exception {
        typed = true;
        if (approved) throw new Problem("Approve was already clicked once");
        FormsSnapshot s = snapshot();
        Element number = field(s, numberField, 0);
        String req = number == null ? "" : number.text();
        click("Approve");
        approved = true;
        click("OK");
        for (long end = System.currentTimeMillis() + 20_000; System.currentTimeMillis() < end; ) {
            FormsSnapshot now = await();
            Element left = field(now, numberField, 0), status = field(now, "Status", 0);
            // A requisition clears to a blank form; a purchase order stays and changes its status.
            if (left != null && left.text().isBlank()
                    || status != null && status.text().toLowerCase().matches("(approved|in process|pre-approved).*")) {
                ui.log(record + " " + req + ": APPROVED" + (status == null || status.text().isBlank() ? "" : " (status " + status.text() + ")"));
                return;
            }
        }
        // Approve is not clicked again: the person decides.
        ui.log(record + " " + req + ": approval NOT confirmed. Check its status in Forms; do not approve twice.");
    }

    // ---- failures ----

    static Set<String> windows(FormsSnapshot s) {
        Set<String> all = new LinkedHashSet<>(s.windows());
        // A dialog is not always listed as a window, but its buttons carry its title.
        s.elements().stream().filter(e -> e.kind().equals("BUTTON")).forEach(e -> all.add(e.window()));
        return all;
    }

    /**
     * What an open message box says, or null. Forms draws its alerts and long-list boxes inside the main frame, not
     * as windows of their own: their buttons and message text are the only sign.
     */
    static String popup(FormsSnapshot s) {
        List<Element> box = s.elements().stream().filter(e -> e.window().equals("Forms main frame")).toList();
        if (box.stream().noneMatch(e -> e.type().endsWith("FormButton") || e.type().endsWith("MultiLineLabel") && !e.text().isBlank()))
            return null;
        String message = texts(box, "MultiLineLabel");
        return message.isEmpty() ? texts(box, "LWLabel") : message;
    }

    static String texts(List<Element> elements, String type) {
        return elements.stream().filter(e -> e.type().endsWith(type)).map(e -> e.text().strip()).filter(t -> !t.isEmpty())
                .distinct().collect(java.util.stream.Collectors.joining(" "));
    }

    static boolean asksToSave(FormsSnapshot s) {
        String said = popup(s);
        return said != null && said.toLowerCase().contains("save the changes")
                || s.windows().stream().anyMatch(w -> w.contains("save the changes"));
    }

    /** An open message box, or a window that does not belong to the forms being filled; else null. */
    static String strange(FormsSnapshot s) {
        String said = popup(s);
        if (said != null) return said;
        if (known.isEmpty()) return null;
        return windows(s).stream().filter(w -> !known.contains(w)).findFirst().map(w -> "a window \"" + w + "\" opened").orElse(null);
    }

    static void check(FormsSnapshot s) throws Refused {
        String said = strange(s);
        if (said != null) throw new Refused(said);
    }

    static void checkStatus() throws Exception {
        String said = statusError();
        if (said != null) throw new Refused(said);
    }

    /**
     * The error on the status bar, or null. The agent does not report that line, so it is taken from the screen and
     * read by the model, only when something is written on it and only once for the same pixels.
     */
    static String statusError() throws Exception {
        VisionAgent.front();
        var line = VisionAgent.robot.createScreenCapture(new Rectangle(forms.x + 8, forms.y + forms.height - 40, VisionAgent.win.width - 30, 16));
        return statusError(line);
    }

    static String statusError(java.awt.image.BufferedImage line) throws Exception {
        int[] pixels = line.getRGB(0, 0, line.getWidth(), line.getHeight(), null, 0, line.getWidth());
        if (Arrays.stream(pixels).filter(p -> ((p >> 16 & 255) + (p >> 8 & 255) + (p & 255)) / 3 < 130).count() < 25) return null; // nothing written
        int key = Arrays.hashCode(pixels);
        String found = statusRead.get(key);
        if (found == null) {
            long since = System.currentTimeMillis();
            var large = new java.awt.image.BufferedImage(line.getWidth() * 2, line.getHeight() * 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var g = large.createGraphics();
            g.drawImage(line, 0, 0, large.getWidth(), large.getHeight(), null);
            g.dispose();
            modelReviews++;
            JsonObject r = VisionAgent.json(VisionAgent.chat("You read the message line of an Oracle Forms status bar.",
                    "Copy the text in the image exactly. Reply with ONLY JSON {\"message\":\"the text\",\"error\":true if it reports "
                            + "that something is wrong or was refused, false for a hint or a success message}.", large, true));
            VisionAgent.took("reading the status bar", since);
            String message = str(r, "message").strip();
            var coded = StatusBarMessage.parse(message); // FRM-, APP- and ORA- codes decide by rule, not by the model
            boolean error = coded.map(m -> m.severity() != StatusBarMessage.Severity.INFO).orElse(str(r, "error").equals("true"));
            found = error ? "status bar: " + message : "";
            ui.log("   status bar: " + message);
            statusRead.put(key, found);
        }
        return found.isEmpty() ? null : found;
    }

    /** Reports what Forms said, then closes its message box so that the value can be corrected. */
    static void refused(JsonObject step, String said) throws Exception {
        failed(step, "Forms reported: " + said);
        dismiss();
    }

    /** OK on an alert, Cancel on a list. A box that asks a question stays for the person. */
    static void dismiss() throws Exception {
        for (int i = 0; i < 3; i++) {
            FormsSnapshot s = snapshot();
            String said = popup(s);
            if (said == null) return;
            List<Element> buttons = s.elements().stream().filter(e -> e.window().equals("Forms main frame") && e.kind().equals("BUTTON") && e.enabled()).toList();
            if (asksToSave(s) || buttons.stream().anyMatch(b -> norm(b.label()).matches("yes|no"))) break;
            // Boxes are listed front to back: an alert's OK comes before the buttons of a list behind it.
            boolean alert = !texts(s.elements().stream().filter(e -> e.window().equals("Forms main frame")).toList(), "MultiLineLabel").isEmpty();
            Element press = buttons.stream().filter(b -> norm(b.label()).equals(alert ? "ok" : "cancel")).findFirst().orElse(null);
            if (press == null) break;
            clickAt(press);
            ui.log("   closed the message with " + FormsSnapshot.baseLabel(press.label()));
            await();
        }
        if (popup(snapshot()) != null) ui.log("   a message is still open. Close it in Forms before resuming.");
    }

    /** Ends the run with the reason. The page offers to resume or abort from the FAILURE line. */
    static void failed(JsonObject step, String error) {
        failures++;
        JsonObject f = new JsonObject();
        f.addProperty("step", describe(step));
        f.addProperty("op", str(step, "op"));
        f.addProperty("field", str(step, "field"));
        f.addProperty("line", line(step));
        f.addProperty("error", error);
        report.add("RUN FAILED: " + describe(step) + ": " + error);
        ui.log("RUN FAILED: " + describe(step) + ": " + error);
        ui.log("FAILURE " + f);
    }

    /**
     * Vision as reviewer, only when the program could not do a step: it may correct the way there. It does not ask.
     * The steps to run instead of the failed one; null ends the run.
     */
    static List<JsonObject> review(String goal, JsonObject step, String problem, Deque<JsonObject> rest, boolean giveUp) throws Exception {
        ui.status("Vision is reviewing the problem");
        modelReviews++;
        JsonObject r = VisionAgent.json(VisionAgent.chat(
                "You operate as the reviewer of a program that fills an Oracle Forms window. A step failed. Look at the screenshot and the field list, "
                        + "say what is wrong, and give corrected steps if the program can get past it without changing any value.\n\n" + OPS,
                "Instruction:\n" + goal + "\nFailed step: " + step + "\nProblem: " + problem + "\nSteps still to do after it: " + rest
                        + "\nFields as the program sees them:\n" + view(snapshot(), true)
                        + "\nReply with ONLY JSON {\"diagnosis\":\"one sentence\",\"steps\":[steps that replace the failed step, not the later ones],"
                        + "\"ask\":\"empty, or what the person must change\"}. "
                        + "Do not add save or approve steps. If the failed step is already complete on screen, give an empty steps list and empty ask.",
                VisionAgent.shot(900 + modelReviews), true));
        ui.log("[VISION REVIEW] " + str(r, "diagnosis"));
        report.add("[VISION REVIEW] " + str(r, "diagnosis"));
        List<JsonObject> fix = new ArrayList<>();
        if (r.has("steps") && r.get("steps").isJsonArray()) r.getAsJsonArray("steps").forEach(x -> fix.add(x.getAsJsonObject()));
        fix.removeIf(f -> str(f, "op").matches("save|approve"));
        if (str(r, "ask").isEmpty() && !giveUp) return fix;
        failed(step, problem + ". " + str(r, "diagnosis") + (str(r, "ask").isEmpty() ? "" : " " + str(r, "ask")));
        return null;
    }

    // ---- the agent's view ----

    static FormsSnapshot snapshot() {
        return agent.snapshot().orElseThrow(() -> new IllegalStateException("the Forms agent is not available"));
    }

    /** Waits until two snapshots in a row are the same. */
    static FormsSnapshot await() throws Exception {
        long since = System.currentTimeMillis();
        Thread.sleep(250);
        FormsSnapshot last = snapshot();
        while (System.currentTimeMillis() - since < 15_000) {
            Thread.sleep(250);
            FormsSnapshot now = snapshot();
            if (now.elements().equals(last.elements())) break;
            last = now;
        }
        VisionAgent.took("waiting for Forms", since);
        return last;
    }

    static String norm(String label) {
        return FormsSnapshot.baseLabel(label).toLowerCase().replaceAll("\\brequired\\b|\\.\\.\\.", "").trim();
    }

    /** The field a step means: exact label, else the only label that contains it or is contained in it. */
    static Element field(FormsSnapshot s, String name, int line) {
        List<Element> all = s.elements().stream()
                .filter(e -> (e.kind().equals("FIELD") || e.kind().equals("LIST")) && !norm(e.label()).isEmpty()).toList();
        String want = norm(name);
        // The Navigator has columns of its own (Description); only the function search's Find box is meant there.
        if (!want.equals("find")) all = all.stream().filter(e -> !e.window().startsWith("Navigator")).toList();
        // Windows are listed front to back after the main frame: a hidden window's field must not take the name.
        String front = front(s);
        List<Element> inFront = all.stream().filter(e -> e.window().equals(front)).toList();
        if (!inFront.isEmpty()) all = inFront;
        List<Element> hits = all.stream().filter(e -> norm(e.label()).equals(want)).toList();
        // "Description" is the header's unless a line is given; "Supplier Site" is the field labelled Site.
        if (hits.isEmpty()) hits = all.stream().filter(e -> norm(e.label()).equals((line > 0 ? "line " : "header ") + want)).toList();
        // Never for "header x" or "line x": that would take another window's plain x while the form is not open.
        if (hits.isEmpty() && !want.matches("(header|line) .*"))
            hits = all.stream().filter(e -> want.endsWith(" " + norm(e.label())) || norm(e.label()).endsWith(" " + want)).toList();
        if (hits.stream().map(e -> e.window() + "|" + norm(e.label())).distinct().count() != 1) return null;
        List<Element> rows = hits.stream().sorted(Comparator.comparingInt(Element::y)).toList();
        int row = Math.max(line, 1) - 1;
        return row < rows.size() ? rows.get(row) : null;
    }

    /** The agent's own count of same-named components, which its TYPE command takes. */
    static int ordinal(FormsSnapshot s, Element wanted) {
        int n = 0;
        for (Element e : s.elements()) {
            if (e.equals(wanted)) return n;
            if (!e.kind().equals("WINDOW") && !e.kind().equals("LABEL") && e.window().equals(wanted.window())
                    && FormsSnapshot.sameLabel(e.label(), wanted.label())) n++;
        }
        return 0;
    }

    static Element focused(FormsSnapshot s) {
        return s.elements().stream().filter(e -> e.focused() && !e.kind().equals("WINDOW")).findFirst().orElse(null);
    }

    static String window(FormsSnapshot s, String name) {
        return s.windows().stream().filter(w -> w.toLowerCase().startsWith(name.toLowerCase().trim())).findFirst().orElse(null);
    }

    /** Inside its own Forms window; a grid column scrolled sideways lies outside it. */
    static boolean visible(FormsSnapshot s, Element e) {
        return s.elements().stream().filter(w -> w.kind().equals("WINDOW") && w.label().equals(e.window())).findFirst()
                .map(w -> e.x() >= w.x() && e.x() + e.width() <= w.x() + w.width() && e.y() >= w.y() && e.y() + e.height() <= w.y() + w.height())
                .orElse(true);
    }

    static void clickAt(Element e) throws Exception {
        VisionAgent.front();
        Robot robot = VisionAgent.robot;
        robot.mouseMove(forms.x + e.x() + e.width() / 2, forms.y + e.y() + e.height() / 2);
        robot.delay(100);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.delay(60);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
    }

    /** The fields of the front window, for drafting a new skill: label, position, and whether it repeats in rows. */
    static JsonArray fields(FormsSnapshot s) {
        String front = front(s);
        Map<String, List<Element>> byLabel = new LinkedHashMap<>();
        for (Element e : s.elements())
            if (e.window().equals(front) && e.kind().matches("FIELD|LIST") && !norm(e.label()).isEmpty())
                byLabel.computeIfAbsent(FormsSnapshot.baseLabel(e.label()), k -> new ArrayList<>()).add(e);
        JsonArray all = new JsonArray();
        byLabel.forEach((label, found) -> {
            Element first = found.stream().min(Comparator.comparingInt(Element::y)).orElseThrow();
            JsonObject f = new JsonObject();
            f.addProperty("label", label.replaceFirst("(?i)\\s*\\bRequired$", ""));
            f.addProperty("x", first.x());
            f.addProperty("y", first.y());
            f.addProperty("rows", found.stream().filter(e -> Math.abs(e.x() - first.x()) < 5).map(Element::y).distinct().count());
            all.add(f);
        });
        return all;
    }

    /** Windows, fields and buttons for the model; a grid column is listed once. Values only when asked. */
    static String view(FormsSnapshot s, boolean values) {
        Map<String, String> lines = new LinkedHashMap<>();
        for (Element e : s.elements()) {
            if (!e.kind().matches("FIELD|LIST|BUTTON") || norm(e.label()).isEmpty()) continue;
            lines.merge(e.window() + ": " + e.kind().toLowerCase() + " '" + FormsSnapshot.baseLabel(e.label()) + "'",
                    (values && !e.text().isBlank() ? " = \"" + e.text() + "\"" : "") + (e.focused() ? " (cursor)" : ""), String::concat);
        }
        StringBuilder b = new StringBuilder("Windows: " + String.join(", ", s.windows()) + "\n");
        lines.forEach((k, v) -> b.append(k).append(v).append('\n'));
        return b.toString();
    }

    static int line(JsonObject step) {
        return step.has("line") && !step.get("line").isJsonNull() ? step.get("line").getAsInt() : 0;
    }

    static String str(JsonObject o, String name) {
        return VisionAgent.str(o, name);
    }

    static String describe(JsonObject s) {
        return switch (str(s, "op")) {
            case "set" -> "set " + str(s, "field") + (line(s) > 0 ? " (line " + line(s) + ")" : "") + " = \"" + str(s, "value") + "\"";
            case "open" -> "open " + str(s, "name");
            default -> (str(s, "op") + " " + str(s, "target") + str(s, "key") + str(s, "path") + str(s, "field")).trim();
        };
    }
}
