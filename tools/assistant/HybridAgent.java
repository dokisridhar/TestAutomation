import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.NavigatorMenu;
import com.centroid.testautomation.core.config.ConfigManager;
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
 * No OCR. Screen, mouse, keyboard, model and progress window come from Assistant.java, which is unchanged.
 *
 * <p>Run from the project root after "mvn compile":
 * java -cp "target/classes:src/test/resources:target/lib/*" tools/assistant/HybridAgent.java --pid N [--no-save] [--no-approve] [--yes-save] [--dry-run] [--discard] task.txt
 * With --plan the file is the JSON that AgentGui.java writes, and the model does no planning.
 */
public class HybridAgent {
    static final FormsAgentClient agent = FormsAgentClient.getInstance();
    static final int MAX_STEPS = 60, MAX_FIXES = 2;
    static Assistant.Progress ui;
    static Rectangle forms; // the Forms window on screen, from the agent
    static boolean noSave, noApprove, yesSave, approved, quick, stay, opened, ready; // ready: the task file already holds the steps (--plan)
    static int modelReviews;
    static final List<String> reviewed = new ArrayList<>(); // what each review was and when, for the Time line
    static String reviewAt = ""; // where the run is, as a review names it

    /**
     * One line for each time the model was asked. The page colors it by tone: ok (confirmed), info (nothing to do)
     * or warn (needs attention). The number is the count already taken by the caller.
     */
    static void reviewed(String tone, String kind, long since, String result) {
        reviewed.add(kind.toLowerCase() + " (" + reviewAt + ")");
        ui.log("[MODEL REVIEW %d %s] %s · %s · %.1f s · %s".formatted(modelReviews, tone, kind, reviewAt,
                (System.currentTimeMillis() - since) / 1000.0, String.valueOf(result).replaceAll("\\s+", " ").strip()));
    }
    static final List<String> how = new ArrayList<>(), report = new ArrayList<>(); // who did what: this step, all steps
    static boolean vision; // the model had to look at the screen for this step
    static String skill = "", record = "record", numberField = "Number"; // from the plan, or the skill a task names
    static String numberTab = ""; // the tab the number and status are on, when they are on one

    static final String OPS = """
            Each step is one object:
            {"op":"open","name":"function name"}                open a form from the Navigator by its function name
            {"op":"set","field":"label","line":0,"value":"..."} fill a field; line is the row number for a table, 0 for a single field; a tick box takes "yes" or "no"
            {"op":"clear","field":"label","line":0}              empty a field that opens with a default
            {"op":"click","target":"button label or description"}
            {"op":"key","key":"e.g. Tab, F4, Ctrl+L"}
            {"op":"menu","path":"File>Switch Responsibility"}
            {"op":"read","field":"label"}
            {"op":"save"}                                        save the record (never a key or click step)
            {"op":"approve"}                                     click Approve and accept the approval window
            "set" already moves to the field, types, leaves it with Tab and checks the value, so add no click or key steps for that.""";

    static final Set<String> knownIds = new HashSet<>(); // the same windows by the agent's id, which a new title keeps
    static final Set<String> known = new HashSet<>(); // the windows of the forms being filled; any other is Forms objecting
    static boolean typed; // this step has typed its value
    static boolean discardUnsaved; // unsaved changes in a form that was already open are thrown away
    static String notes = ""; // what is written about these forms, for planning and for reviewing a failed step
    static final List<JsonObject> entered = new ArrayList<>(); // values set since the last save, for the check by eye
    static final Map<String, String> captured = new HashMap<>(); // numbers one transaction hands to the next
    static int failures;
    static boolean unconfirmed; // an approval that Forms did not show as done
    static int exit; // of the first step that did not succeed: 1 failed, 2 stopped, 3 approval not confirmed
    static final java.util.concurrent.BlockingQueue<String> next = new java.util.concurrent.LinkedBlockingQueue<>(); // later workflow steps

    /** Forms reported an error, in a message box or on the status bar: no other way of typing will help. */
    static final class Refused extends Exception {
        Refused(String said) { super(said); }
    }
    static final Map<Integer, String> statusRead = new HashMap<>(); // the status line as read, by its pixels
    static String statusShown = ""; // the last coded message the agent reported
    static final Set<String> INFORMATION = Messages.passing(); // status line codes that do not stop the run
    static final Set<String> informed = new LinkedHashSet<>(); // those messages, as Forms showed them

    /** A step that could not be done or did not check out. */
    static final class Problem extends Exception {
        Problem(String message) { super(message); }
    }

    public static void main(String[] args) throws Exception {
        Store.migrate();
        Path home = Path.of("tools/assistant"), task = null;
        boolean dry = false, leaving = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--pid" -> Assistant.pid = args[++i];
                case "--model" -> Assistant.model = args[++i];
                case "--no-ai" -> Assistant.useAi = false;
                case "--no-save" -> noSave = true;
                case "--no-approve" -> noApprove = true;
                case "--yes-save" -> yesSave = true; // the person has already agreed to the save
                case "--dry-run" -> dry = true;
                case "--unattended" -> Assistant.unattended = true; // never ask; fail instead
                case "--video" -> Video.on = true;
                case "--discard" -> discardUnsaved = true; // chosen on the page: answer No to a save question
                case "--leave" -> leaving = true; // no task: exit Oracle Forms and log out
                case "--quick" -> quick = true; // a workflow runs the next step straight away
                case "--stay" -> stay = true; // more steps of a workflow follow in this window, one "NEXT" line each
                case "--plan" -> ready = true; // the task file is JSON {"goal", "steps"}; answers come on standard input
                default -> task = Path.of(args[i]);
            }
        }
        if (leaving && Assistant.pid == null) leave(); // no Forms client is open: only the web session is left
        if (Assistant.pid == null || task == null && !leaving) throw new IllegalArgumentException("usage: --pid <forms pid> [--no-save] [--no-approve] [--yes-save] [--dry-run] [--unattended] <task file>");
        // The program that started this one shows each line as it happens, so nothing may sit in a buffer.
        if (ready) System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, java.nio.charset.StandardCharsets.UTF_8));
        System.setProperty("forms.agent.pid", Assistant.pid); // the agent must use this Forms client, not another open one
        long begun = System.currentTimeMillis();
        int[] b = agent.windowBounds().orElseThrow(() -> new IllegalStateException("the Forms agent did not report the Forms window"));
        forms = new Rectangle(b[0], b[1], b[2], b[3]);
        Assistant.win = new Rectangle(forms);
        if (leaving) Files.createDirectories(Assistant.out = Path.of("target/assistant/sign-out")); // not a run of its own
        else newRunFolder();
        Assistant.robot = new Robot();
        ui = Assistant.progress = new Assistant.Progress();
        // Beside Forms when there is room, else minimized: it never covers Forms, so screenshots show the whole window.
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        int x = forms.x + forms.width + 6;
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            if (screen.width - x >= 360) ui.frame.setBounds(x, forms.y, screen.width - x, forms.height);
            else ui.tuckAway();
        });
        ui.log("Forms window " + forms.width + "x" + forms.height + " at " + forms.x + "," + forms.y);
        if (ready) listen();
        if (leaving) leave();
        while (true) {
            try {
                ui.log("Bringing the Forms window to the front");
                Assistant.front(); // the Forms window comes forward before anything is read or typed, check-only runs too
                String text = Files.readString(task);
                if (stay) ui.begin(str(JsonParser.parseString(text).getAsJsonObject(), "heading"));
                Video.start(Assistant.out);
                run(text, home, dry);
                ended(Assistant.stop ? 2 : unconfirmed ? 3 : failures > 0 ? 1 : 0);
            } catch (Exception e) {
                ui.log("STOPPED: " + e.getMessage());
                ended(Assistant.stop ? 2 : 1);
            }
            Video.stop(Assistant.out);
            Shots.summary();
            long total = System.currentTimeMillis() - begun;
            ui.log("Time: %.0f s in total, %d model reviews".formatted(total / 1000.0, modelReviews)
                    + (reviewed.isEmpty() ? "" : ": " + String.join(", ", reviewed)));
            Assistant.spent.forEach((what, ms) -> ui.log("   %s: %.0f s".formatted(what, ms / 1000.0)));
            if (!stay) break;
            System.out.println("STEP END");
            ui.status("Step finished. Waiting for the next one");
            String line = next.take();
            if (line.isEmpty()) break;
            JsonObject then = JsonParser.parseString(line).getAsJsonObject();
            forget();
            mode(str(then, "mode"));
            dry = str(then, "mode").equals("check");
            task = Path.of(str(then, "file"));
            begun = System.currentTimeMillis();
            newRunFolder();
        }
        ui.status("Finished. Log: " + Assistant.out);
        if (!dry && !quick && !Assistant.unattended) Thread.sleep(8_000);
        System.exit(exit);
    }

    /**
     * After a run that succeeded, when asked for: exits Oracle Forms, then logs out of the web pages, and ends the
     * program. The run stays successful whatever happens here, so a problem is only said.
     */
    static void leave() {
        int code = 0;
        try {
            if (Assistant.pid != null) exitForms();
            OpenForms.logOut(HybridAgent::say);
        } catch (Exception e) {
            say("NOT SIGNED OUT: " + e.getMessage());
            code = 1;
        }
        System.exit(code);
    }

    static void say(String line) {
        if (ui == null) System.out.println(line);
        else ui.log(line);
    }

    /** Whether Forms is asking to be exited: the question is in a box inside the main window. */
    static boolean asksToExit(FormsSnapshot s, String question) {
        String said = popup(s);
        return said != null && said.contains(question)
                || s.elements().stream().anyMatch(e -> e.kind().equals("LABEL") && (e.label() + " " + e.text()).contains(question));
    }

    /** Closes the open forms, presses F4 on the Navigator and answers OK to the exit question only. */
    static void exitForms() throws Exception {
        say("Exiting Oracle Forms");
        Assistant.front();
        closeForms();
        String question = ConfigManager.getInstance().get("assistant.exit.question", "Exit Oracle Applications?");
        FormsSnapshot s = snapshot();
        if (!asksToExit(s, question)) {
            if (!front(s).startsWith("Navigator")) throw new Problem("the Navigator is not in front");
            Assistant.press("F4");
            for (long end = System.currentTimeMillis() + 10_000; !asksToExit(s = await(), question); )
                if (System.currentTimeMillis() > end) throw new Problem("F4 on the Navigator did not ask \"" + question + "\"");
        }
        var answered = agent.click("Forms main frame", "OK", 0);
        if (!answered.ok()) throw new Problem("OK on the exit question: " + answered.why());
        long pid = Long.parseLong(Assistant.pid);
        for (long end = System.currentTimeMillis() + 30_000; ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)
                && agent.snapshot().map(open -> !open.windows().isEmpty()).orElse(false); Thread.sleep(500))
            if (System.currentTimeMillis() > end) throw new Problem("Forms is still open after OK");
        say("Oracle Forms is closed");
    }

    /** A workflow runs several steps in one process: the first that did not succeed gives the exit code. */
    static void ended(int code) {
        if (exit == 0) exit = code;
    }

    static void newRunFolder() throws java.io.IOException {
        Assistant.out = Path.of(".ta-profile/assistant-runs", "hybrid-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(Assistant.out);
    }

    /** The same choices the command line makes, for a step that arrives while this program is running. */
    static void mode(String mode) {
        noSave = mode.equals("fill");
        noApprove = mode.equals("save");
        yesSave = mode.equals("save") || mode.equals("approve");
    }

    /** Nothing a finished step noted may carry into the next one. */
    static void forget() {
        approved = opened = vision = typed = false;
        failures = modelReviews = 0;
        reviewed.clear();
        reviewAt = "";
        unconfirmed = false;
        how.clear();
        report.clear();
        last = "";
        known.clear();
        knownIds.clear();
        entered.clear();
        Shots.forget();
        captured.clear();
        statusRead.clear();
        statusShown = "";
        said = "";
        Stuck.offered.clear();
        Review.forget();
        Fixes.forget();
        corrections.clear();
        Assistant.spent.clear();
        Assistant.result = Assistant.number = "";
    }

    /** Lines from the program that started this one (AgentGui) answer questions; "stop" stops the run. */
    static void listen() {
        Thread reader = new Thread(() -> {
            new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).lines().forEach(line -> {
                if (line.startsWith("NEXT ")) {
                    next.offer(line.substring(5));
                    return;
                }
                if (line.equals("stop")) Assistant.stop = true;
                ui.answers.offer(line);
            });
            next.offer(""); // the program that started this one has no more steps
        });
        reader.setDaemon(true);
        reader.start();
    }

    static JsonObject planSchema() {
        JsonObject s = Schema.text(), n = Schema.number();
        return Schema.object("steps", Schema.list(Schema.anyOf(
                Schema.step("open", "name", s),
                Schema.step("set", "field", s, "line", n, "value", s),
                Schema.step("clear", "field", s, "line", n),
                Schema.step("click", "target", s),
                Schema.step("key", "key", s),
                Schema.step("menu", "path", s),
                Schema.step("read", "field", s),
                Schema.step("save"),
                Schema.step("approve"))));
    }

    static void run(String goal, Path home, boolean dry) throws Exception {
        JsonObject given = ready ? JsonParser.parseString(goal).getAsJsonObject() : null;
        if (ready) {
            goal = str(given, "goal");
            skill = str(given, "skill");
            record = str(given, "record");
            numberField = str(given, "number");
            numberTab = str(given, "numberTab");
        } else {
            skill = Store.named(goal);
            if (!skill.isEmpty() && Files.exists(Store.definition(skill))) {
                JsonObject definition = JsonParser.parseString(Files.readString(Store.definition(skill))).getAsJsonObject();
                if (definition.has("record")) record = str(definition, "record");
                if (definition.has("number")) numberField = str(definition, "number");
            }
            ui.status("Planning with " + Assistant.model);
        }
        // The general Forms skill, then the one for this transaction if there is one.
        String skills = Files.readString(Store.notes("forms"));
        Path ownNotes = Store.notes(skill);
        if (Files.exists(ownNotes)) skills += "\n" + Files.readString(ownNotes);
        notes = skills;
        Shots.automatic = given != null && given.has("pictures")
                ? given.getAsJsonArray("pictures").asList().stream().map(JsonElement::getAsString).toList() : Shots.KINDS;
        ui.log("Task: " + skill + " | " + (dry ? "check only" : noSave ? "fill, do not save" : noApprove ? "fill and save" : "fill, save and approve"));
        ui.log("RUN_ID " + Assistant.out.getFileName().toString().substring(7)); // the page links the step to this run in History
        String computer = "";
        try {
            computer = java.net.InetAddress.getLocalHost().getHostName();
        } catch (java.net.UnknownHostException e) {
            // the report says it was not recorded
        }
        ConfigManager config = ConfigManager.getInstance();
        ui.log(Report.runBy(System.getProperty("user.name"), computer, Verified.host(config.get("app.base.url", "")),
                config.get("app.username", ""))); // for the audit report
        ui.log("Request: " + goal);
        JsonObject planned = ready ? given : Assistant.json(Assistant.chat(
                "You turn a user's instruction into the steps a program carries out in an Oracle Forms window.\n\n" + OPS + "\n\nForms knowledge:\n" + skills,
                "Instruction:\n" + goal + "\nWhat is open now:\n" + view(snapshot(), false)
                        + "\nUse these field labels where they apply. Reply with ONLY JSON {\"steps\":[...]}.", null, planSchema()));
        webMenu = str(planned, "menu");
        if (planned.has("vars")) planned.getAsJsonObject("vars").asMap().forEach((k, v) -> captured.put(k, v.getAsString()));
        String read = SignedIn.ofWindow(Assistant.pid), who = read.isEmpty() ? SignedIn.configured() : read;
        if (!who.isEmpty()) captured.put(SignedIn.NAME, who);
        if (planned.toString().contains(SignedIn.TOKEN)) ui.log(SignedIn.TOKEN + " is " + (who.isEmpty() ? "not known" : who
                + (read.isEmpty() ? " (the sign-in user name: this Forms window was not opened by the assistant)" : " (as the web page showed it)")));
        // The next document of a data file: what the last one left in Forms is closed first.
        if (!dry && str(planned, "fresh").equals("true")) closeForms();
        Deque<JsonObject> todo = new ArrayDeque<>();
        planned.getAsJsonArray("steps").forEach(s -> todo.add(s.getAsJsonObject()));
        // The plan's own steps and those that succeeded, so that a verified plan can keep what was needed besides.
        List<JsonObject> own = todo.stream().filter(s -> !str(s, "kept").equals("true")).toList(), done = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        todo.forEach(s -> labels.add(describe(s)));
        ui.plan(labels);
        if (dry) {
            for (JsonObject s : todo) if (str(s, "op").matches("responsibility|responsibilities|functions")) {
                perform(s);
            } else if (str(s, "op").equals("open")) {
                ui.log("Opening " + str(s, "name"));
                open(str(s, "name"), str(s, "name"), str(s, "path")); // the fields can only be looked for on the open form
                ui.log("   " + str(s, "name") + " is open  <" + String.join("; ", how) + ">");
                ui.log("DETAILS " + details(snapshot()));
                ui.log("FIELDS " + fields(snapshot()));
            } else if (str(s, "op").equals("set")) {
                FormsSnapshot now = snapshot();
                Element e = field(now, str(s, "field"), line(s));
                ui.log("   " + describe(s) + " -> " + (e == null ? "not in the current view" + (str(s, "tab").isEmpty() ? "" : ", expected on tab " + str(s, "tab")) : FormsSnapshot.baseLabel(e.label()) + " in window " + e.window() + " at " + e.x() + "," + e.y()));
            }
            if (todo.isEmpty()) { // no steps: read the form the person has in front, to draft a skill from it
                FormsSnapshot now = snapshot();
                String front = front(now);
                if (front.isEmpty() || front.startsWith("Navigator")) throw new IllegalStateException("no form is open. Open it in Forms first.");
                ui.log("WINDOW " + front);
                ui.log("DETAILS " + details(now));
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
        for (int n = 1; !Assistant.stop; n++) {
            if (todo.isEmpty()) {
                if (failures > 0 || lastSet == null) break;
                Thread.sleep(1500); // the last value's error can take a moment to appear
                String late = explained(strange(await()));
                if (late == null) late = statusError();
                if (late == null) break;
                int pushed = objected(task, lastSet, null, "Forms reported: " + late, todo, ++fixes > MAX_FIXES);
                if (pushed < 0) break;
                fixQueue += pushed;
                lastSet = null; // entering it again sets it again
                continue;
            }
            if (n > limit) throw new IllegalStateException("reached " + limit + " steps");
            JsonObject step = todo.poll();
            if (fixQueue > 0) fixQueue--;
            else {
                planStep++;
                fixes = 0;
                Review.forget();
            }
            ui.step(planStep);
            ui.status(describe(step));
            long since = System.currentTimeMillis();
            how.clear();
            acts.clear();
            vision = false;
            long waited = Assistant.spent.getOrDefault("waiting for Forms", 0L);
            ui.log("Step " + n + ": " + describe(step));
            reviewAt = "step " + n;
            typed = false;
            boolean sets = str(step, "op").equals("set");
            try {
                // Forms can open its upload page by itself as a value is set: what was open before is noted first.
                if (sets && WebHandoff.answers(todo.peek())) WebHandoff.note(todo.peek());
                if (!perform(step)) break;
                if (str(step, "op").equals("open") && !opened) {
                    opened = true;
                    learn(snapshot()); // the form just opened is expected: blank() may switch tabs, which judges windows
                    blank();
                }
                Fixes.succeeded(step);
                if (sets) lastSet = step;
                else learn(snapshot()); // what a click or a menu opened on purpose belongs to the run
                // A click or a key may open a box on purpose; everything else must leave no error behind.
                if (!str(step, "op").matches("click|key|menu|read|expect|wait|selectall|ask|function|responsibility|picture|pointer|scroll") && how.stream().noneMatch(h -> h.startsWith("already"))
                        && !(sets && WebHandoff.awaited(snapshot()))) { // the next step answers that question
                    check(snapshot());
                    checkStatus();
                }
                keepActions();
                done.add(step);
                mark(n + ". " + describe(step) + "   ok, %.1f s, %.1f s waiting for Forms".formatted((System.currentTimeMillis() - since) / 1000.0,
                        (Assistant.spent.getOrDefault("waiting for Forms", 0L) - waited) / 1000.0), fixQueue > 0 || fixes > 0);
            } catch (Refused r) {
                int pushed = objected(task, blame(r.getMessage(), lastSet, step), step, "Forms reported: " + r.getMessage(), todo, ++fixes > MAX_FIXES);
                if (pushed < 0) break;
                fixQueue += pushed;
            } catch (Problem p) {
                String unexpected = explained(strange(snapshot()));
                if (unexpected == null) unexpected = statusError();
                if (unexpected != null) {
                    int pushed = objected(task, blame(unexpected, lastSet, step), step, "Forms reported: " + unexpected, todo, ++fixes > MAX_FIXES);
                    if (pushed < 0) break;
                    fixQueue += pushed;
                    continue;
                }
                mark(n + ". " + describe(step) + "   FAILED: " + p.getMessage() + ", %.1f s".formatted((System.currentTimeMillis() - since) / 1000.0), fixQueue > 0 || fixes > 0);
                // What creates, saves or approves is never tried a second time.
                if (str(step, "op").matches("save|approve|button") || str(step, "commit").equals("true")
                        || str(step, "op").equals("read") && !str(step, "as").isEmpty()) {
                    failed(step, p.getMessage());
                    break;
                }
                List<JsonObject> learned = Fixes.forStep(notes, step);
                if (!learned.isEmpty()) { // what worked before, without asking the model
                    ui.log("[LEARNED FIX] " + learned.stream().map(HybridAgent::describe).collect(java.util.stream.Collectors.joining(", ")));
                    todo.addFirst(step);
                    for (int i = learned.size() - 1; i >= 0; i--) todo.addFirst(learned.get(i));
                    fixQueue += learned.size() + 1;
                    continue;
                }
                List<JsonObject> fix = review(task, step, p.getMessage(), todo, ++fixes > MAX_FIXES);
                if (fix == null) { // vision has no way on: the person chooses one
                    int pushed = Stuck.options(step, step, p.getMessage() + said, todo);
                    if (pushed < 0) break;
                    fixQueue += pushed;
                    continue;
                }
                for (int i = fix.size() - 1; i >= 0; i--) todo.addFirst(fix.get(i));
                fixQueue += fix.size();
            } catch (Exception x) { // anything else that ends a step, offered the same way
                int pushed = Stuck.options(step, step, x.getMessage(), todo);
                if (pushed < 0) break;
                fixQueue += pushed;
            }
        }
        Files.writeString(Assistant.out.resolve(Verified.CORRECTED), Verified.beyond(own, done).toString());
        ui.log(Assistant.stop ? "Stopped by the user." : failures > 0 ? "Run failed." : todo.isEmpty() ? "All steps done." : "Run ended early.");
        ui.log("Who did each step (planning was the model):");
        report.forEach(ui::log);
        if (!informed.isEmpty()) {
            ui.log("Messages from Forms that were only information (the run carried on):");
            informed.forEach(m -> ui.log("   " + m));
        }
        if (failures == 0 && todo.isEmpty()) correctSkill();
        remember();
    }

    /** Offers to write the names this run really used into the skill and its notes, where they differ. */
    static void correctSkill() {
        if (Assistant.stop || skill.isEmpty() || skill.equals("new")) return;
        for (Names.Correction c : corrections) {
            Path file = Store.definition(skill), own = Store.notes(skill);
            try {
                JsonObject form = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : new JsonObject();
                List<String> changes = Names.update(form, c);
                String before = Files.exists(own) ? Files.readString(own) : "", after = Names.renamed(before, c);
                boolean inNotes = !after.equals(before);
                String differs = "This run used the " + c.what() + " \"" + c.to() + "\" where it was given \"" + c.from() + "\".";
                if (changes.isEmpty() && !inNotes) {
                    ui.log(differs + " The skill does not have that name: correct it in the request, sample or settings it came from.");
                    continue;
                }
                if (inNotes) changes.add("Notes: the same name is replaced in " + own);
                if (Assistant.unattended || quick) {
                    ui.log(differs + " To correct skill " + skill + ":\n" + String.join("\n", changes));
                    continue;
                }
                if (Stuck.choose(differs + " Update the skill?\n" + String.join("\n", changes),
                        List.of("Yes, update the skill", "No")) != 0) continue;
                Versions.keep(skill, "before a name correction");
                if (Files.exists(file)) Files.writeString(file, new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(form) + "\n");
                if (inNotes) Files.writeString(own, after);
                ui.log("Updated skill " + skill);
            } catch (Exception e) {
                ui.log("The skill was not updated: " + e.getMessage());
            }
        }
        corrections.clear();
    }

    /** Offers to keep the corrections that worked, so that the next run does them without the model. */
    static void remember() {
        if (Assistant.stop || skill.isEmpty() || skill.equals("new")) return;
        for (Fixes.Candidate c : Fixes.worked) {
            String entry = Fixes.entry(c);
            if (entry == null) continue;
            Path file = Store.notes(skill);
            try {
                String before = Files.exists(file) ? Files.readString(file) : "# Skill: " + skill + "\n";
                String after = Fixes.add(before, entry);
                if (after.equals(before)) continue;
                // Nobody to ask, or a workflow that goes straight on: the log says what could be added.
                if (Assistant.unattended || quick) {
                    ui.log("A correction worked. To keep it, add under \"" + Fixes.HEADING + "\" in " + file + ":\n" + entry);
                    continue;
                }
                if (Stuck.choose("This correction worked. Remember it for next time?\n" + entry,
                        List.of("Yes, remember it", "No")) != 0) continue;
                Versions.keep(skill, "before a learned correction");
                Files.writeString(file, after);
                ui.log("Remembered in " + file);
            } catch (Exception e) {
                ui.log("The correction was not remembered: " + e.getMessage());
            }
        }
        Fixes.worked.clear();
    }

    static void mark(String line, boolean corrected) {
        String who = (vision ? "[AGENT + VISION]" : "[AGENT]") + (corrected ? " (on vision's correction)" : "");
        String entry = who + " " + line + (how.isEmpty() ? "" : "  <" + String.join("; ", how) + ">");
        ui.log(entry);
        report.add(entry);
    }

    // ---- what a step did, kept so that a run can be exported to the test framework ----

    static final List<JsonObject> acts = new ArrayList<>(); // of this step; kept only when it succeeds

    static void did(String op, String... pairs) {
        JsonObject a = new JsonObject();
        a.addProperty("op", op);
        for (int i = 0; i < pairs.length; i += 2) a.addProperty(pairs[i], pairs[i + 1]);
        acts.add(a);
    }

    static void keepActions() {
        if (acts.isEmpty() || Assistant.out == null) return;
        StringBuilder lines = new StringBuilder();
        acts.forEach(a -> lines.append(a).append('\n'));
        acts.clear();
        try {
            Files.writeString(Assistant.out.resolve(FrameworkLink.ACTIONS), lines,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (java.io.IOException e) {
            ui.log("The step was not kept for export: " + e.getMessage());
        }
    }

    // ---- steps, done through the Forms agent ----

    static String webMenu = ""; // the request's web menu path to the form, kept for export

    static String raw = ""; // the value being set as the plan wrote it, with any {name} in it

    /** False ends the run. */
    static boolean perform(JsonObject given) throws Exception {
        JsonObject step = given.deepCopy(); // {name} in any of its texts stands for a value read, asked or entered earlier
        for (var part : step.entrySet())
            if (part.getValue().isJsonPrimitive() && part.getValue().getAsJsonPrimitive().isString()
                    && !str(given, "op").equals("pick")) // a value pick is not given is asked for when the list opens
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
        if (noSave && op.equals("webpage")) { // what a web page finishes is written into the record
            lookOver();
            ui.log("Stopping before " + str(step, "button") + " (--no-save): its web page writes to the record.");
            return false;
        }
        if (noSave && op.equals("upload")) { // the file is sent to the server
            lookOver();
            ui.log("Stopping before the file is uploaded (--no-save).");
            return false;
        }
        if (noSave && op.equals("pointer") && str(step, "gesture").matches("click|double")) { // what is there has no name
            lookOver();
            ui.log("Stopping before a click by position (--no-save): what it presses has no name. Check the form.");
            return false;
        }
        if (noSave && op.equals("button")) {
            lookOver();
            ui.log("Stopping before " + str(step, "button") + " (--no-save). Check the form.");
            return false;
        }
        if (noApprove && op.equals("approve")) {
            ui.log("Stopping before approve (--no-approve).");
            return false;
        }
        boolean commit = str(step, "commit").equals("true");
        if (commit || op.equals("save") || op.equals("approve")) verifyImportant();
        if (noSave && commit) {
            lookOver();
            ui.log("Stopping before " + target + " (--no-save): it creates the " + record + ".");
            return false;
        }
        if (commit || op.equals("save") || op.equals("approve")) ui.log("COMMIT " + (commit ? target : op));
        switch (op) {
            case "webpage" -> {
                verifyImportant();
                try { // never tried again by itself: the page may hold choices already made
                    WebHandoff.run(step);
                    did("other", "about", describe(step));
                } catch (Exception e) {
                    failed(step, e.getMessage());
                    return false;
                }
            }
            case "upload" -> {
                verifyImportant();
                try { // never sent a second time: it may have arrived
                    WebHandoff.upload(step);
                    did("other", "about", describe(step));
                } catch (Exception e) {
                    failed(step, e.getMessage());
                    return false;
                }
            }
            case "button" -> {
                verifyImportant();
                ui.log("COMMIT " + str(step, "button"));
                try { // never pressed a second time: it may have worked
                    pressOnce(str(step, "button"), str(step, "done"));
                    did("click", "label", str(step, "button"));
                } catch (Exception e) {
                    failed(step, e.getMessage());
                    return false;
                }
            }
            case "open" -> {
                open(str(step, "name"), str(step, "window").isEmpty() ? str(step, "name") : str(step, "window"), str(step, "path"));
                did("open", "name", str(step, "name"), "path", str(step, "path"), "menu", webMenu, "responsibility", currentResponsibility(snapshot()));
            }
            case "set" -> {
                raw = str(given, "value");
                Shots.last = null;
                showTab(str(step, "tab"), str(step, "field"), line(step));
                set(str(step, "field"), line(step), str(step, "value"));
                entered.add(step);
                if (Shots.last != null) {
                    Shots.fields.put(step, Shots.last);
                    Shots.windows.put(step, Shots.lastWindow);
                }
            }
            case "clear" -> {
                Assistant.front();
                clear(snapshot(), str(step, "field"), line(step));
                how.add("cleared");
                did("other", "about", describe(step));
            }
            case "wait" -> {
                Thread.sleep(1000L * Integer.parseInt(str(step, "seconds")));
                did("wait", "value", str(step, "seconds"));
            }
            case "picture" -> {
                Assistant.front();
                await();
                String name = str(step, "name");
                Shots.screen(null, !name.isEmpty() ? name : last.isEmpty() ? "picture" : "after " + last);
            }
            case "pointer" -> {
                pointer(str(step, "gesture"), step);
                did("other", "about", describe(step));
            }
            case "scroll" -> {
                Assistant.front();
                var r = agent.wheel(Integer.parseInt(str(step, "x")), Integer.parseInt(str(step, "y")), str(step, "direction"),
                        Integer.parseInt(str(step, "notches")));
                if (!r.ok()) throw new Problem("the agent could not scroll: " + r.why());
                await();
                did("other", "about", describe(step));
            }
            case "selectall" -> {
                SelectLines.all(str(step, "window"));
                did("selectall", "window", str(step, "window"));
                how.add("all lines ticked by agent");
                await();
            }
            case "click" -> {
                Element shown = button(snapshot(), target);
                if (shown == null) shown = tickBox(snapshot(), target);
                if (commit) create(target);
                else if (str(step, "opens").startsWith("page")) WebHandoff.view(target, str(step, "opens").equals("page-closed"));
                else click(target);
                if (shown != null) did("click", "window", shown.window(), "label", target);
                else did("other", "about", "click " + target + " (found by sight)");
            }
            case "functions" -> functions();
            case "responsibilities" -> responsibilities();
            case "responsibility" -> {
                responsibility(str(step, "name"));
                did("responsibility", "name", str(step, "name"));
            }
            case "function" -> function(str(step, "name"));
            case "pick" -> {
                pick(str(step, "value"));
                did("other", "about", describe(step));
            }
            case "key" -> {
                Assistant.press(key);
                await();
                did("key", "value", key);
            }
            case "menu" -> {
                var r = agent.menu(str(step, "path").replace(">", " > "));
                if (!r.ok()) throw new Problem("menu: " + r.why());
                await();
                did("menu", "value", str(step, "path").replaceAll("\\s*>\\s*", " > "));
            }
            case "read" -> {
                String as = str(step, "as");
                boolean optional = str(step, "optional").equals("true");
                // The run may have left another tab in front, the lines' for instance.
                try {
                    showTab(str(step, "tab"), str(step, "field"), line(step));
                } catch (Problem p) {
                    if (!optional) throw p;
                }
                Element e = field(snapshot(), str(step, "field"), line(step));
                // A number handed on may belong to a window that is still opening.
                for (long end = System.currentTimeMillis() + (optional ? 2000 : 20_000); !as.isEmpty() && (e == null || e.text().isBlank())
                        && System.currentTimeMillis() < end; ) e = field(await(), str(step, "field"), line(step));
                if (optional && (e == null || e.text().isBlank())) {
                    ui.log("   no " + str(step, "field") + " to read");
                    break;
                }
                if (e == null) throw new Problem("no field " + str(step, "field"));
                if (!as.isEmpty()) {
                    if (e.text().isBlank()) throw new Problem(str(step, "field") + " is empty");
                    captured.put(as, e.text().trim());
                    outcome(as, str(step, "title").isEmpty() ? str(step, "field") : str(step, "title"), e.text().trim());
                    did("capture", "window", e.window(), "label", e.label(), "as", as);
                }
                ui.log("   " + str(step, "field") + " = \"" + e.text() + "\"");
            }
            case "expect" -> { // what the request says the saved record must show
                String name = str(step, "field"), wanted = str(step, "value");
                int row = line(step);
                String shown = row > 0 ? name + " (line " + row + ")" : name;
                showTab(str(step, "tab"), name, row);
                Element e = null;
                for (long end = System.currentTimeMillis() + 10_000; System.currentTimeMillis() < end; Thread.sleep(500)) {
                    e = field(await(), name, row);
                    if (e != null && shows(e, wanted)) break;
                }
                // A form cleared by approval shows a new record's defaults, which prove nothing.
                Element number = approved ? field(snapshot(), numberField, 0) : null;
                String wrong = number != null && number.text().isBlank() ? "the form was cleared, so " + shown + " could not be checked"
                        : e == null ? "no field " + shown + " to check"
                        : shows(e, wanted) ? "" : shown + " shows \"" + e.text().trim() + "\" instead of \"" + wanted + "\"";
                outcome("check " + shown, shown + " check", wrong.isEmpty() ? e.text().trim() + " (as expected)" : "FAILED: " + wrong);
                did("other", "about", describe(step) + " (the framework has no step that checks a field's value)");
                if (!wrong.isEmpty()) { // the record exists: nothing is entered or tried again
                    Shots.screen(null, "check failed");
                    failed(step, wrong);
                    return false;
                }
                how.add("checked by agent");
            }
            case "ask" -> { // a value the person gives during the run, or a part they do by hand
                String answer = ui.ask(str(step, "question") + " (type stop to end the run)").trim();
                if (answer.equalsIgnoreCase("stop")) throw new IllegalStateException("stopped at: " + str(step, "question"));
                if (!str(step, "as").isEmpty()) captured.put(str(step, "as"), answer);
                Assistant.front();
                await();
            }
            case "save" -> {
                if (!str(step, "number").isEmpty()) numberField = str(step, "number");
                if (step.has("numberTab")) numberTab = str(step, "numberTab");
                if (!str(step, "record").isEmpty()) record = str(step, "record");
                save();
            }
            case "approve" -> {
                if (str(step, "again").equals("true")) approved = false; // another record of the flow
                if (!str(step, "number").isEmpty()) numberField = str(step, "number");
                if (step.has("numberTab")) numberTab = str(step, "numberTab");
                if (!str(step, "record").isEmpty()) record = str(step, "record");
                approve();
            }
            default -> throw new Problem("unknown step " + op);
        }
        if (commit) { // the step that creates the record: keep what Forms shows after it
            await();
            Shots.screen("create", "after " + target);
        }
        if (!op.equals("picture")) last = describe(step);
        return true;
    }

    static String last = ""; // the step before, which names a picture that was given no name

    /** "{requisition_number}" becomes the number an earlier step read. */
    static String filled(String value) throws Problem {
        for (var c : captured.entrySet()) value = value.replace("{" + c.getKey() + "}", c.getValue());
        // Once more: a value taken from another may itself have named who is signed in.
        value = value.replace(SignedIn.TOKEN, captured.getOrDefault(SignedIn.NAME, SignedIn.TOKEN));
        if (value.contains(SignedIn.TOKEN))
            throw new Problem("who is signed in is not known: give the user name under Sign-in and menu");
        if (value.matches(".*\\{\\w+\\}.*")) throw new Problem("no number was read for " + value);
        return value;
    }

    /** A result worth keeping: shown in the summary, and handed to later steps of a workflow. */
    static void outcome(String name, String title, String value) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("title", title);
        o.addProperty("value", value);
        ui.log("OUTCOME " + o);
    }

    /** The responsibility Forms is in, from the Navigator window's title; empty when no title says. */
    static String currentResponsibility(FormsSnapshot s) {
        return s.windows().stream().filter(w -> w.startsWith("Navigator - ")).map(w -> w.substring(12).trim()).findFirst().orElse("");
    }

    static void responsibility(String name) throws Exception {
        Assistant.front();
        FormsSnapshot s = settled(snapshot());
        String now = currentResponsibility(s);
        JsonObject saved = Names.saved();
        if (saved.has("responsibilities") && Names.match(name, saved.getAsJsonArray("responsibilities").asList().stream()
                .map(JsonElement::getAsString).toList()).isPresent())
            name = resolve(name, saved.getAsJsonArray("responsibilities").asList().stream().map(JsonElement::getAsString).toList(), "responsibility");
        if (now.equalsIgnoreCase(name)) {
            how.add("already in this responsibility");
            return;
        }
        ui.log("   responsibility " + (now.isEmpty() ? "not shown" : "is " + now) + ", switching to " + name);
        name = switchTo(name);
        for (long end = System.currentTimeMillis() + 20_000; !currentResponsibility(s = await()).equalsIgnoreCase(name); ) {
            s = settled(s);
            if (System.currentTimeMillis() > end) throw new Problem("Forms did not switch to " + name
                    + (currentResponsibility(s).isEmpty() ? "" : "; it shows " + currentResponsibility(s)));
        }
        how.add("switched with File > Switch Responsibility");
    }

    static final Set<Names.Correction> corrections = new LinkedHashSet<>(); // offered to the skill after the run

    /** The model's reading of a name the typo rule cannot settle, out of the real ones only; the person confirms it. */
    static Optional<String> suggestion(String wanted, List<String> offered, String what) {
        if (!Assistant.useAi || Assistant.unattended) return Optional.empty();
        try {
            List<String> real = Names.closest(wanted, offered, 150);
            List<String> answers = new ArrayList<>(real);
            answers.add("none");
            String reply = Assistant.str(Assistant.json(Assistant.chat(
                    "You match a name a person typed to one Oracle EBS " + what + " from a list. Allow for abbreviations and "
                            + "spelling mistakes. Answer none unless one is clearly meant; never swap one organization or number for another.",
                    "Typed: " + wanted + "\nList:\n" + String.join("\n", real) + "\nReply with ONLY JSON {\"name\":\"...\"}.", null,
                    Schema.object("name", Schema.oneOf(answers)))), "name");
            return real.contains(reply) ? Optional.of(reply) : Optional.empty();
        } catch (Exception e) {
            ui.log("   no suggestion from the model: " + e.getMessage());
            return Optional.empty();
        }
    }

    /** The windows of open forms and their dialogs, front to back: all but the main frame and the Navigator. */
    static List<String> openForms(FormsSnapshot s) {
        return s.windows().stream().filter(w -> !w.equals("Forms main frame") && !w.startsWith("Navigator")).toList();
    }

    /**
     * Closes every open form, until only the Navigator is left: Forms disables Switch Responsibility while a form is
     * open. File > Close Form is used, or F4 where that is not offered (a dialog). Either is used only with a form in
     * front, as F4 on the bare Navigator exits Oracle Applications. A question about saving is the person's to answer.
     */
    static void closeForms() throws Exception {
        FormsSnapshot s = snapshot();
        for (int tries = 0; !openForms(s = settled(s)).isEmpty(); tries++) {
            String form = openForms(s).get(0);
            if (tries == 10) throw new Problem("the open forms did not close: close \"" + form + "\" in Forms");
            Element cancel = listCancel(s, form);
            if (cancel != null) { // a list left open, by a stopped run say, ignores Close Form
                ui.log("   cancelling the list " + form);
                clickAt(cancel);
                s = await();
                continue;
            }
            if (!front(s).equals(form)) { // the Navigator is in front of it
                s = bringForward(form);
            }
            ui.log("   closing " + form);
            if (!agent.menu("File > Close Form").ok()) Assistant.press("F4");
            s = await();
        }
    }

    /** The Cancel button of a window that is a list to choose from: it has a Find box and rows. Else null. */
    static Element listCancel(FormsSnapshot s, String window) {
        List<Element> in = s.elements().stream().filter(e -> e.window().equals(window)).toList();
        if (in.stream().noneMatch(e -> e.kind().equals("ROW"))
                || in.stream().noneMatch(e -> e.kind().equals("FIELD") && norm(e.label()).equals("find"))) return null;
        return in.stream().filter(e -> e.kind().equals("BUTTON") && e.enabled() && e.label().startsWith("Cancel"))
                .findFirst().orElse(null);
    }

    /**
     * Forms with no question about saving open. Where the run was started with --discard the question is answered No;
     * otherwise it is the person's to answer, and the run stops.
     */
    static FormsSnapshot settled(FormsSnapshot s) throws Exception {
        for (int answered = 0; asksToSave(s); answered++) {
            // The question is a box inside the main window, or a window of its own named by the question, whose
            // buttons carry their shortcut ("No ALT N").
            Element no = s.elements().stream().filter(e -> (e.window().equals("Forms main frame") || e.window().contains("save the changes"))
                    && e.kind().equals("BUTTON") && e.enabled() && norm(FormsSnapshot.baseLabel(e.label())).equals("no"))
                    .findFirst().orElse(null);
            if (!discardUnsaved || no == null || answered == 5) throw new IllegalStateException(SAVE_QUESTION);
            ui.log("   discarding the unsaved changes (No to the save question)");
            clickAt(no);
            s = await();
        }
        return s;
    }

    /**
     * Brings an open window to the front from the Window menu. Forms lists the open windows there, each with a number
     * before its title, only once the menu has been opened.
     */
    static FormsSnapshot bringForward(String window) throws Exception {
        String failed = "close the form \"" + window + "\" in Forms";
        var opened = agent.menu("Window");
        if (!opened.ok()) throw new Problem(failed + ": " + opened.why());
        String entry = windowEntry(await().elements().stream().filter(e -> e.kind().equals("MENUITEM")).map(Element::label).toList(), window);
        if (entry == null) {
            Assistant.press("ESC"); // the menu is not left open
            throw new Problem(failed + ": the Window menu does not list it");
        }
        var picked = agent.menu(entry);
        if (!picked.ok()) throw new Problem(failed + ": " + picked.why());
        FormsSnapshot s = await();
        if (!front(s).equals(window)) throw new Problem(failed + ": it did not come to the front");
        return s;
    }

    /** The menu path of a window's entry in the Window menu, such as "Window > 2 Title"; null when it is not listed. */
    static String windowEntry(List<String> menu, String window) {
        String numbered = "Window > \\S+ " + java.util.regex.Pattern.quote(window);
        return menu.stream().filter(path -> path.matches(numbered)).findFirst().orElse(null);
    }

    /** Opens File > Switch Responsibility; the list stays open. Returns the rows it shows, which may be only the first of many. */
    static FormsSnapshot switchList() throws Exception {
        closeForms();
        var shown = agent.menu("File > Switch Responsibility");
        if (!shown.ok()) throw new Problem("File > Switch Responsibility: " + shown.why());
        FormsSnapshot s = await();
        for (long end = System.currentTimeMillis() + 3000; listRows(s).isEmpty() && System.currentTimeMillis() < end; ) s = await();
        return s;
    }

    /**
     * Picks a responsibility in File > Switch Responsibility and returns its name. The list is long and shows only its
     * first rows, so the name is typed into Find, as for a function. When that finds no such name, the list is filtered
     * by the first word alone, to offer what is near.
     */
    static String switchTo(String name) throws Exception {
        String before = currentResponsibility(snapshot());
        FormsSnapshot s = switchList();
        List<String> first = names(listRows(s));
        String header = Names.column(first);
        if (field(s, "Find", 0) == null) { // a short list without a Find box shows all its names
            name = resolve(name, Names.firstColumn(first, header), "responsibility");
            pickRow(s, name, header, "responsibility");
            return name;
        }
        Found found = search(name, header, "responsibility");
        if (found.list() == null) return found.shorter() ? taken(name, before) : name;
        pickRow(found.list(), found.name(), header, "responsibility");
        return found.name();
    }

    /**
     * Where a search of an open list ended: the name meant, and the list filtered to show it. No list means Forms
     * closed it, having taken the only match; "shorter" says that match was for less than the whole name.
     */
    record Found(String name, FormsSnapshot list, boolean shorter) {}

    /**
     * Searches an open list for a name. A long list shows only its first rows, so the name is typed into Find before
     * anything is judged. Only when that shows no such name is the list filtered by the first word, to offer what is near.
     */
    static Found search(String name, String header, String what) throws Exception {
        FormsSnapshot s = filter(name, what);
        if (s == null || rowNamed(s, name, header) != null) return new Found(name, s, false);
        String word = name.trim().split("[^\\p{L}\\p{N}]+")[0];
        s = filter(word, what);
        if (s != null && listRows(s).isEmpty()) s = filter("%", what);
        if (s == null) return new Found(name, null, true);
        String real = resolve(name, Names.firstColumn(names(listRows(s)), header), what);
        if (rowNamed(s, real, header) == null) s = filter(real, what);
        return new Found(real, s, false);
    }

    /**
     * Forms took the only responsibility a shorter filter matched and closed the list. The Navigator title says which
     * one; it is accepted only when it is the one meant.
     */
    static String taken(String wanted, String before) throws Exception {
        String now = currentResponsibility(await());
        for (long end = System.currentTimeMillis() + 10_000; (now.isEmpty() || now.equals(before)) && System.currentTimeMillis() < end; )
            now = currentResponsibility(await());
        if (Names.match(wanted, List.of(now)).isEmpty()) throw new Problem("there is no responsibility called " + wanted
                + (now.isEmpty() ? "" : "; Forms took the only one the filter matched, " + now));
        return resolve(wanted, List.of(now), "responsibility");
    }

    /** Filters the open list by a name. Null when Forms closed it, which it does when one row matches. */
    static FormsSnapshot filter(String name, String what) throws Exception {
        FormsSnapshot s = snapshot();
        Element find = clear(s, "Find", 0);
        var r = agent.type(find.window(), find.label(), ordinal(snapshot(), find), name);
        if (!r.ok()) throw new Problem("typing the " + what + " name: " + r.why());
        s = await();
        if (!listOpen(s, find.window())) return null;
        click("Find");
        s = await();
        return listOpen(s, find.window()) ? s : null;
    }

    /** The form that a function opens may have a Find box of its own: only the list's window counts. */
    static boolean listOpen(FormsSnapshot s, String window) {
        Element find = field(s, "Find", 0);
        return find != null && find.window().equals(window);
    }

    static Element rowNamed(FormsSnapshot s, String name, String header) {
        return listRows(s).stream().filter(e -> Names.firstColumn(names(List.of(e)), header).stream()
                .anyMatch(n -> n.equalsIgnoreCase(name.trim()))).findFirst().orElse(null);
    }

    static void pickRow(FormsSnapshot s, String name, String header, String what) throws Exception {
        Element row = rowNamed(s, name, header);
        if (row == null) throw new Problem("the list has no " + what + " called " + name);
        if (s.selectedRow(row.window()).filter(r -> r.label().equals(row.label())).isEmpty()) {
            clickAt(row);
            await();
        }
        click("OK");
    }

    static List<String> names(List<Element> rows) {
        return rows.stream().map(e -> e.label().replaceFirst("^[^:]*:", "").trim()).filter(n -> !n.isEmpty()).toList();
    }

    /**
     * The name in the list that is meant. A clear typo is corrected and said; a doubtful one is for the person to
     * choose. With nothing to choose from, or no choice, the name is kept and the list reports it as missing.
     */
    static String resolve(String wanted, List<String> offered, String what) throws Exception {
        if (offered.isEmpty()) return wanted;
        Optional<String> found = Names.match(wanted, offered);
        if (found.isEmpty()) {
            List<String> near = new ArrayList<>(Names.closest(wanted, offered, Stuck.MAX_CHOICES));
            Optional<String> guess = suggestion(wanted, offered, what);
            guess.ifPresent(g -> {
                near.remove(g);
                near.add(0, g);
                if (near.size() > Stuck.MAX_CHOICES) near.remove(near.size() - 1);
            });
            int n = Stuck.choose("There is no " + what + " called \"" + wanted + "\". Which one is meant?"
                    + guess.map(g -> " The model suggests the first: " + g + ".").orElse(""), near);
            if (n < 0) throw new IllegalStateException("no " + what + " called " + wanted + ". The closest: " + String.join("; ", near));
            found = Optional.of(near.get(n));
            Assistant.front();
        }
        if (!found.get().equalsIgnoreCase(wanted)) {
            ui.log("   corrected " + what + " \"" + wanted + "\" to \"" + found.get() + "\"");
            how.add("name corrected to " + found.get());
            corrections.add(new Names.Correction(what, wanted, found.get()));
        }
        return found.get();
    }

    /** Takes a row out of a list Forms has opened, by typing into its Find box when it has one. */
    static void choose(FormsSnapshot s, String value, String what) throws Exception {
        if (field(s, "Find", 0) != null) {
            Element find = clear(s, "Find", 0);
            var r = agent.type(find.window(), find.label(), ordinal(snapshot(), find), value);
            if (!r.ok()) throw new Problem("typing the " + what + ": " + r.why());
            s = await();
            if (field(s, "Find", 0) == null) return; // the only match closes the list by itself
            click("Find");
            s = await();
            if (field(s, "Find", 0) == null) return;
        }
        Element row = named(listRows(s), value);
        if (row != null && s.selectedRow(row.window()).filter(r -> r.label().equals(row.label())).isEmpty()) clickAt(row);
        else if (row == null && s.elements().stream().anyMatch(e -> e.kind().equals("ROW") && !e.window().startsWith("Navigator")))
            throw new Problem("the list has no " + what + " called " + value);
        await();
        click("OK");
    }

    /**
     * The row of a list that goes by this name: its whole text, or its first column. A row reads "Heading:value
     * Heading:value" and a heading may be several words, so the second heading is taken to be words every row has
     * there: "Adjustment" is then not the row "Adjustment Reversal". One row of several columns cannot be split.
     */
    static Element named(List<Element> rows, String value) {
        String want = value.trim().toLowerCase(java.util.Locale.ROOT);
        for (Element row : rows) if (row.label().trim().equalsIgnoreCase(want)) return row;
        for (Element row : rows) {
            String[] parts = row.label().trim().toLowerCase(java.util.Locale.ROOT).split(":", -1);
            if (parts.length == 2 && parts[1].trim().equals(want)) return row;
            if (parts.length < 3 || rows.size() < 2 || !parts[1].startsWith(want + " ")) continue;
            String heading = parts[1].substring(want.length());
            if (rows.stream().allMatch(other -> {
                String[] its = other.label().trim().toLowerCase(java.util.Locale.ROOT).split(":", -1);
                return its.length > 2 && its[1].endsWith(heading);
            })) return row;
        }
        return null;
    }

    /** A function that may show no window of its own, such as Change Organization: typed into the function finder. */
    static void function(String name) throws Exception {
        FormsSnapshot s = snapshot();
        List<String> names = NavigatorMenu.path(name);
        if (names.size() > 1) {
            if (menuRead(s) || menuRead(s = await())) {
                follow(name);
                return;
            }
            name = names.get(names.size() - 1);
            byName(name);
        }
        if (asksToSave(s)) throw new IllegalStateException(SAVE_QUESTION);
        String front = front(s);
        if (!front.isEmpty() && !front.startsWith("Navigator") && field(s, "Find", 0) == null) {
            var shown = agent.menu("View > Show Navigator");
            if (!shown.ok()) throw new Problem("the Navigator could not be shown: " + shown.why());
            s = await();
        }
        if (field(s, "Find", 0) == null) Assistant.press("Ctrl+L");
        for (long end = System.currentTimeMillis() + 8000; field(s = await(), "Find", 0) == null; )
            if (System.currentTimeMillis() > end) throw new Problem("Ctrl+L did not open a window with a Find box");
        Element finder = field(s, "Find", 0);
        String header = Names.column(names(listRows(s)));
        Found found = search(name, header, "function");
        if (found.shorter()) throw new Problem("there is no function called " + name + "; Forms ran the only one its first word matched");
        if (found.list() != null) pickRow(found.list(), found.name(), header, "function");
        how.add("run from the function list");
        for (long end = System.currentTimeMillis() + 5000; System.currentTimeMillis() < end; ) {
            FormsSnapshot now = await();
            Element box = field(now, "Find", 0);
            if (box == null || !box.window().equals(finder.window())) break;
        }
    }

    /**
     * After a function that asks which one (an organization, say): with several, Forms opens a list; with one, nothing
     * opens and there is nothing to do. A message that there is none stops the step through the usual check.
     */
    static void pick(String value) throws Exception {
        FormsSnapshot s = await();
        for (long end = System.currentTimeMillis() + 3000; field(s, "Find", 0) == null && listRows(s).isEmpty()
                && popup(s) == null && System.currentTimeMillis() < end; ) s = await();
        if (field(s, "Find", 0) == null && listRows(s).isEmpty()) {
            if (popup(s) == null) how.add("no list opened: the only one is used");
            return; // a message is reported by the check after this step
        }
        if (value.matches("\\{\\w+\\}")) value = captured.getOrDefault(value.substring(1, value.length() - 1), "");
        if (value.isEmpty()) {
            List<String> rows = listRows(s).stream().map(Element::label).limit(Stuck.MAX_CHOICES).toList();
            if (rows.isEmpty()) value = ui.ask("Forms asks which one to use. Type its name, or stop.").trim();
            else {
                int n = Stuck.choose("Forms asks which one to use.", rows);
                value = n < 0 ? "stop" : rows.get(n);
            }
            if (value.isEmpty() || value.equalsIgnoreCase("stop")) throw new IllegalStateException("stopped at a list Forms opened");
            Assistant.front();
            s = await();
        }
        choose(s, value, "entry");
        how.add("picked " + value);
    }

    static List<Element> listRows(FormsSnapshot s) {
        return s.elements().stream().filter(e -> e.kind().equals("ROW") && !e.window().startsWith("Navigator")).toList();
    }

    static final String SAVE_QUESTION = "Forms asks whether to save the changes on the form that was open. "
            + "Answer it in Forms (Yes saves that record, No discards it), then resume.";

    static void open(String name, String expected, String path) throws Exception {
        FormsSnapshot s = snapshot();
        if (!skill.equals("new")) s = settled(s);
        String front = front(s), open = window(s, expected);
        if (open != null && open.equals(front)) {
            how.add("already open");
            return;
        }
        // A form in front hides the Navigator, and Ctrl+L there opens that field's list of values.
        if (!front.isEmpty() && !front.startsWith("Navigator") && field(s, "Find", 0) == null) {
            var shown = agent.menu("View > Show Navigator");
            if (!shown.ok()) throw new Problem("another form is in front and the Navigator could not be shown: " + shown.why());
            how.add("Navigator shown from the View menu");
            s = await();
        }
        if (!path.isEmpty()) {
            if (menuRead(s) || menuRead(s = await())) {
                follow(path);
                if (!formOpens(expected)) throw new Problem("the form " + name + " did not open from " + path);
                return;
            }
            byName(name);
        }
        if (field(s, "Find", 0) == null) Assistant.press("Ctrl+L");
        for (long end = System.currentTimeMillis() + 8000; field(s = await(), "Find", 0) == null; )
            if (System.currentTimeMillis() > end) throw new Problem("Ctrl+L did not open a window with a Find box");
        String header = Names.column(names(listRows(snapshot())));
        Found found = search(name, header, "function");
        if (expected.equals(name)) expected = found.name();
        how.add("Ctrl+L by keyboard, name typed by agent over the %");
        if (found.list() != null) {
            if (formOpens(expected)) return;
            pickRow(found.list(), found.name(), header, "function");
        }
        if (!formOpens(expected)) throw new Problem("the form " + found.name() + " did not open"
                + (found.shorter() ? ": there is no function of that name, and Forms ran the only one its first word matched" : ""));
    }

    /** Whether the Navigator's menu entries can be read; some Forms windows give none, though they are on screen. */
    static boolean menuRead(FormsSnapshot s) {
        return s.elements().stream().anyMatch(e -> e.kind().equals("ROW") && e.window().startsWith("Navigator"));
    }

    static void byName(String function) {
        ui.log("   the Navigator menu cannot be read, so " + function + " is looked up by name with Ctrl+L");
        how.add("menu not readable: looked up by name");
    }

    /**
     * Opens "Menu > Submenu > Function" in the Navigator one level at a time, so that the same name at another level or
     * under another menu is never taken. A closed menu is opened; the last name is the function.
     */
    static void follow(String path) throws Exception {
        List<String> names = new ArrayList<>(NavigatorMenu.path(path));
        FormsSnapshot s = snapshot();
        String front = front(s);
        if (!front.isEmpty() && !front.startsWith("Navigator")) {
            var shown = agent.menu("View > Show Navigator");
            if (!shown.ok()) throw new Problem("the Navigator could not be shown: " + shown.why());
            s = await();
        }
        for (int i = 0; i < names.size(); i++) {
            List<Element> rows = s.elements().stream()
                    .filter(e -> e.kind().equals("ROW") && e.window().startsWith("Navigator")).toList();
            Element parent = i == 0 ? null : NavigatorMenu.find(rows, names.subList(0, i)).orElse(null);
            if (i == 0 || parent != null) names.set(i, resolve(names.get(i),
                    NavigatorMenu.children(rows, parent).stream().map(NavigatorMenu::name).toList(), "menu entry"));
            Element row = NavigatorMenu.find(rows, names.subList(0, i + 1)).orElseThrow(() ->
                    new Problem("the Navigator has no " + String.join(" > ", names) + " in this responsibility"));
            boolean last = i == names.size() - 1;
            if (!last && NavigatorMenu.openFolder(row)) continue; // Enter would close it
            if (last && (NavigatorMenu.openFolder(row) || NavigatorMenu.closedFolder(row)))
                throw new Problem(path + " is a menu, not a function: add the name under it");
            if (!row.enabled()) throw new Problem(names.get(i) + " is scrolled out of the Navigator list");
            clickAt(row);
            await();
            Assistant.press("Enter");
            s = await();
        }
        how.add("followed " + String.join(" > ", names) + " in the Navigator");
    }

    static boolean formOpens(String name) throws Exception {
        for (long end = System.currentTimeMillis() + 4000; System.currentTimeMillis() < end; Thread.sleep(300)) {
            if (discardUnsaved) settled(snapshot());
            if (asksToSave(snapshot())) {
                // Without --discard, saving or discarding another record is the person's decision.
                if (!skill.equals("new")) throw new IllegalStateException(SAVE_QUESTION); // a run does not stop to ask
                String answer = ui.ask("Forms asks whether to save the changes on the form that was open. Answer it in Forms "
                        + "(Yes saves that record, No discards it), then type done. Type stop to end the run.").trim();
                if (!answer.equalsIgnoreCase("done")) throw new IllegalStateException("stopped at the save question; answer it in Forms");
                Assistant.front();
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
    static void blank() throws Exception {
        showNumber();
        Element number = field(snapshot(), numberField, 0);
        if (number != null && !number.text().isBlank())
            throw new IllegalStateException("the form already shows " + record + " " + number.text()
                    + ". Clear it (F8) or close it (F4) in Forms, then run again.");
    }

    /** Brings the number back into view: filling the lines may have left their tab in front. */
    static void showNumber() throws Exception {
        try {
            showTab(numberTab, numberField, 0);
        } catch (Refused r) {
            throw r;
        } catch (Problem p) {
            ui.log("   " + p.getMessage()); // what reads the number next says what that means
        }
    }

    /** Empties a field with Clear Field (F5) and returns it, with the cursor in it. Backspace only for what F5 leaves, as in a Find box. */
    static Element clear(FormsSnapshot s, String name, int line) throws Exception {
        Element e = field(s, name, line);
        if (!e.focused()) {
            moveTo(s, e, name, line);
            e = field(snapshot(), name, line);
        }
        if (e == null || !e.focused()) throw new Problem("the cursor did not get into " + name);
        if (e.text().isEmpty()) return e;
        Assistant.press("F5");
        e = field(await(), name, line);
        if (e != null && !e.text().isEmpty()) {
            Assistant.press("End");
            for (int i = e.text().length(); i > 0; i--) Assistant.press("Back_Space");
            e = field(await(), name, line);
        }
        if (e == null || !e.text().isEmpty()) throw new Problem("could not empty " + name);
        return e;
    }

    /**
     * Brings the field's tab to the front; "Line Items > Pricing" is one tab inside another. The agent says which tab
     * is selected and clicks another one: a field of a tab opened earlier is still reported, so its being there proves
     * nothing. A Forms client started before the agent knew tabs gets a vision click when the field is not there.
     */
    static void showTab(String tab, String name, int line) throws Exception {
        if (tab.isEmpty()) return;
        Assistant.front();
        check(snapshot());
        for (String each : tab.split(">")) {
            String one = each.trim(), front = front(snapshot());
            List<String[]> listed = agent.tabs().stream().map(l -> l.split("\t"))
                    .filter(p -> p.length > 4 && p[1].equals(front) && p[2].equalsIgnoreCase(one)).toList();
            if (listed.stream().anyMatch(p -> p[3].equals("true"))) continue;
            if (!listed.isEmpty() && agent.tab(front, one).ok()) {
                how.add("tab " + one + " clicked by the agent");
                did("tab", "window", front, "label", one);
            } else if (field(snapshot(), name, line) == null) {
                click(one);
                did("tab", "window", front, "label", one);
            }
            await();
        }
        // Forms redraws a tab page after the click has been answered, so the field is waited for.
        for (long end = System.currentTimeMillis() + 8000; field(snapshot(), name, line) == null && System.currentTimeMillis() < end; ) Thread.sleep(500);
        if (field(snapshot(), name, line) == null) throw new Problem("no field " + name + " after opening the tab " + tab);
    }

    /** Everything a read found on the front window, kept with the skill for editing it later. Never any value. */
    static JsonObject details(FormsSnapshot s) {
        String front = front(s);
        List<String[]> tabs = agent.tabs().stream().map(l -> l.split("\t")).filter(p -> p.length > 4 && p[1].equals(front))
                .sorted(Comparator.comparingInt((String[] p) -> Integer.parseInt(p[4]))).toList();
        String open = tabs.stream().filter(p -> p[3].equals("true")).map(p -> p[2]).collect(java.util.stream.Collectors.joining(" > "));
        Map<String, JsonObject> items = new LinkedHashMap<>();
        for (Element e : s.elements()) {
            String label = plainLabel(e.label()).replaceFirst("(?i)\\s*\\bRequired$", "");
            if (!e.window().equals(front) || !e.kind().matches("FIELD|LIST|CHECK|BUTTON") || !label.matches("(?s).*\\p{Alnum}.*")) continue;
            item(items, open, e.kind(), label);
        }
        tabs.forEach(p -> item(items, "", "TAB", p[2]));
        JsonObject out = new JsonObject();
        out.addProperty("window", front.replaceFirst("\\s+[-\u2013]\\s+.*$", "")); // the rest of a title names a record
        out.addProperty("tab", open);
        JsonArray all = new JsonArray();
        items.values().forEach(all::add);
        out.add("items", all);
        return out;
    }

    static void item(Map<String, JsonObject> items, String tab, String kind, String label) {
        JsonObject o = items.computeIfAbsent(kind + "|" + label, k -> new JsonObject());
        o.addProperty("tab", tab);
        o.addProperty("kind", kind);
        o.addProperty("label", label);
    }

    static String written(String value) {
        // The framework knows nothing of who is signed in, so it is given the name.
        return raw.contains("{") && !raw.contains(SignedIn.TOKEN) ? raw : value;
    }

    static void set(String name, int line, String value) throws Exception {
        Assistant.front(); // the agent reports no cursor while another program is in front
        FormsSnapshot s = snapshot();
        check(s);
        Element e = field(s, name, line);
        if (e == null) throw new Problem("no field '" + name + "'" + (line > 0 ? " on line " + line : "") + " in the open windows");
        if (e.kind().equals("CHECK")) {
            tick(s, e, name, line, value);
            return;
        }
        // Forms keeps the cursor in a value it refused, so a field with the cursor is typed again.
        if (!e.focused() && (same(e.text(), value) || chosen(e.text(), value))) {
            how.add("already had the value");
            // Kept for export all the same: a later replay starts from a form that may not hold it.
            did(e.kind().equals("LIST") ? "choose" : "enter", "window", e.window(), "label", e.label(), "value", written(value));
            did("key", "value", "Tab");
            if (visible(s, e)) Shots.field(e, name + " = " + value + " (already there)");
            return;
        }
        if (!e.enabled()) throw new Problem("field " + e.label() + " is disabled");
        if (e.kind().equals("LIST")) { // a drop-down takes no End or Backspace: its items are cycled through
            try {
                int at = ordinal(s, e);
                if (at == 0) PopListChooser.choose(e.window(), e.label(), value);
                else cycle(e, at, value); // the chooser only reaches the first list of a name
            } catch (RuntimeException refused) { // a protected list just keeps its value: the status bar says why
                throw new Problem(withReason(refused.getMessage(), statusError()));
            }
            typed = true;
            how.add("chosen from the list by agent");
            Thread.sleep(250);
            Shots.field(e, name + " = " + value);
            Assistant.press("Tab");
            check(defaulted());
            did("choose", "window", e.window(), "label", e.label(), "value", written(value));
            did("key", "value", "Tab");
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
        did("enter", "window", e.window(), "label", e.label(), "value", written(value));
        boolean listBefore = !listRows(s).isEmpty() || field(s, "Find", 0) != null;
        Thread.sleep(250);
        Shots.field(e, name + (line > 0 ? " on line " + line : "") + " = " + value);
        if (Shots.aiOn() && Shots.truncated(e, value)) wholeValue(e, name + (line > 0 ? " on line " + line : ""));
        Assistant.press("Tab"); // Forms validates on leaving the field
        did("key", "value", "Tab");
        s = defaulted();
        // Forms opens a list when more than one value fits what was typed: the exact one is taken from it.
        if (!listBefore && !norm(name).equals("find") && (!listRows(s).isEmpty() || field(s, "Find", 0) != null)) {
            choose(s, value, "entry");
            how.add("picked from the list that opened");
            s = defaulted();
        }
        if (WebHandoff.awaited(s)) { // Forms opened its page as the cursor left: the upload step answers the question
            how.add("Forms asks about the upload");
            return;
        }
        check(s);
        Element after = field(s, name, line);
        if (after == null) return; // Tab moved to another tab page; the value left the view
        if (completed(after.text(), value)) how.add("Forms completed it to " + after.text());
        else if (!same(after.text(), value))
            throw new Problem(name + " shows \"" + after.text() + "\" instead of \"" + value + "\""
                    + (after.role().endsWith("read-only") ? " (Forms does not let this field be edited)" : ""));
        how.add("value read back by agent");
    }

    /** Picks an item of a drop-down on a further line: its first letter steps through the items until it shows. */
    static void cycle(Element list, int at, String value) throws Exception {
        if (value.isBlank() || !agent.focus(list.window(), list.label(), at))
            throw new Problem("the list " + list.label() + " could not be reached");
        Set<String> seen = new HashSet<>();
        for (int i = 0; i <= 15; i++) {
            String shown = snapshot().elements().stream().filter(o -> o.kind().equals("LIST") && o.window().equals(list.window())
                    && o.label().equals(list.label()) && o.y() == list.y() && o.x() == list.x()).map(o -> o.text().trim()).findFirst().orElse("");
            if (shown.equalsIgnoreCase(value.trim())) return;
            if (!seen.add(shown.toLowerCase()) && i > 1) break;
            var r = agent.type(list.window(), list.label(), at, value.trim().substring(0, 1));
            if (!r.ok()) throw new Problem("the agent could not type: " + r.why());
            Thread.sleep(300);
        }
        throw new Problem("could not choose \"" + value + "\" in " + list.label());
    }

    /** A gesture at a place in the Forms window, for what has no name. */
    static void pointer(String gesture, JsonObject step) throws Exception {
        Assistant.front();
        int[] window = agent.windowBounds().orElseThrow(() -> new Problem("the Forms agent did not report the Forms window"));
        int x = inside(step, "x", window[2]), y = inside(step, "y", window[3]);
        Robot robot = Assistant.robot;
        int button = gesture.equals("right") ? InputEvent.BUTTON3_DOWN_MASK : InputEvent.BUTTON1_DOWN_MASK;
        robot.mouseMove(window[0] + x, window[1] + y);
        robot.delay(100);
        if (gesture.equals("drag")) {
            int toX = inside(step, "toX", window[2]), toY = inside(step, "toY", window[3]);
            robot.mousePress(button);
            for (int i = 1; i <= 10; i++) {
                robot.mouseMove(window[0] + x + (toX - x) * i / 10, window[1] + y + (toY - y) * i / 10);
                robot.delay(30);
            }
            robot.mouseRelease(button);
        } else for (int i = gesture.equals("double") ? 2 : 1; i > 0; i--) {
            robot.mousePress(button);
            robot.delay(60);
            robot.mouseRelease(button);
            robot.delay(60);
        }
        how.add(gesture + " by position");
        await();
    }

    static int inside(JsonObject step, String name, int size) throws Problem {
        int at = Integer.parseInt(str(step, name));
        if (at < 0 || at >= size) throw new Problem("the position " + at + " is outside the Forms window: record the step again");
        return at;
    }

    /** A tick box is clicked only when it is not already as wanted, then read back: a second click would undo it. */
    static void tick(FormsSnapshot s, Element box, String name, int line, String value) throws Exception {
        Boolean wanted = ticked(value);
        if (wanted == null) throw new Problem(name + " is a tick box: give yes or no, not \"" + value + "\"");
        if (holdsTick(box, value)) {
            how.add("already had the value");
            if (visible(s, box)) Shots.field(box, name + " = " + value + " (already there)");
            return;
        }
        if (!box.enabled()) throw new Problem("field " + box.label() + " is disabled");
        clickAt(box);
        typed = true;
        did("click", "window", box.window(), "label", plainLabel(box.label()));
        FormsSnapshot after = await();
        check(after);
        Element now = field(after, name, line);
        if (now == null || !holdsTick(now, value)) throw new Problem(name + " is still " + (wanted ? "not ticked" : "ticked") + " after the click");
        Shots.field(now, name + " = " + value);
        how.add("tick box clicked and read back by agent");
    }

    /** What a step's value asks of a tick box, or null when it says neither. */
    static Boolean ticked(String value) {
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        return v.matches("yes|y|true|on|tick|ticked|check|checked|selected") ? Boolean.TRUE
                : v.matches("no|n|false|off|untick|unticked|uncheck|unchecked|clear|cleared") ? Boolean.FALSE : null;
    }

    static boolean holdsTick(Element box, String value) {
        Boolean wanted = ticked(value);
        return wanted != null && wanted == Boolean.parseBoolean(box.text().trim());
    }

    /** Whether a field reads as wanted; a tick box reads true or false whatever words the request uses. */
    static boolean shows(Element e, String wanted) {
        return e.kind().equals("CHECK") ? holdsTick(e, wanted) : e.text().trim().equalsIgnoreCase(wanted);
    }

    /** A reading that is only part of the value, as a field too narrow for it shows. */
    static boolean cutOff(String wanted, String shown) {
        String a = wanted.toLowerCase().replaceAll("[^a-z0-9]", ""), b = shown.toLowerCase().replaceAll("[^a-z0-9]", "");
        // the letter at the cut is half hidden and can be read as another one
        return b.length() > 8 && b.length() < a.length() && (a.contains(b.substring(1)) || a.contains(b.substring(0, b.length() - 1)));
    }

    /**
     * A value too long for its box is seen whole in the Forms editor (Edit Field, Ctrl+E). The editor's picture takes
     * the place of the field's, and Esc leaves the field as it was. The cursor must be in the field.
     */
    static void wholeValue(Element field, String about) throws Exception {
        Set<String> before = new HashSet<>();
        snapshot().elements().forEach(e -> before.add(place(e)));
        Assistant.press("CTRL+E");
        List<Element> opened = await().elements().stream().filter(e -> !before.contains(place(e))).toList();
        Element text = opened.stream().filter(e -> e.window().equals("Editor") && e.type().endsWith("TextArea")).findFirst().orElse(null);
        if (opened.stream().noneMatch(e -> e.window().equals("Editor"))) {
            ui.log("   " + about + " is cut off by its box and the editor did not open");
            return;
        }
        if (text != null) {
            Shots.field(text, about + " (whole value, in the editor)");
            if (Shots.last != null) Shots.whole.add(Shots.last);
        }
        Assistant.press("ESC"); // cancels the editor
        if (await().elements().stream().anyMatch(e -> e.window().equals("Editor"))) throw new Problem("the editor of " + about + " did not close");
    }

    static String place(Element e) {
        return e.kind() + "|" + e.window() + "|" + e.x() + "|" + e.y() + "|" + e.width() + "|" + e.height();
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
        for (int i = 0; i < 14 && !Assistant.stop; i++) {
            FormsSnapshot here = snapshot();
            check(here); // no more keys once Forms has raised a window
            Element now = field(here, name, line);
            if (now != null && now.focused()) {
                how.add(key + " x" + i + " to reach the column, cursor checked by agent");
                if (!entered) for (int k = 0; k < i; k++) did("key", "value", key);
                return;
            }
            Assistant.press(key);
            await();
        }
        throw new Problem("could not reach " + name + " with " + key);
    }

    static final java.util.regex.Pattern ITEM_CLICK =
            java.util.regex.Pattern.compile("(?i)(select|open|expand|collapse) (tree entry|grid cell) (.+)");

    /** Button from the agent's view; only when it has none by that name, vision finds it on the screen. */
    static void click(String target) throws Exception {
        var item = ITEM_CLICK.matcher(target);
        if (item.matches()) { // a tree entry or grid cell: the agent presses it, there is nothing to find by sight
            agent.pressItem(item.group(2).equalsIgnoreCase("tree entry"), item.group(3).strip(), item.group(1).toLowerCase(java.util.Locale.ROOT));
            how.add(target + " done by the agent");
            await();
            return;
        }
        Element found = button(snapshot(), target);
        if (found == null) found = tickBox(snapshot(), target);
        if (found != null) {
            clickAt(found);
            how.add(target + " clicked where the agent reports it");
        } else if (agent.click("", target, 0).ok()) { // a toolbar button or a list entry, known only by name
            how.add(target + " pressed by the agent on a toolbar or list");
        } else {
            vision = true;
            if (!Shots.aiOn() || !Assistant.click(target, 1, ui)) throw new Problem("neither the agent nor vision found " + target);
            how.add(target + " located by vision");
        }
        await();
    }

    /** The tick box a click names, or null. */
    static Element tickBox(FormsSnapshot s, String target) {
        Element e = field(s, target, 0);
        return e != null && e.kind().equals("CHECK") && e.enabled() ? e : null;
    }

    /**
     * The enabled button of this name on the form that has the cursor (the front window when nothing has it), or null
     * when no window has such a button. Several forms can carry the same title, so a form is told apart by its own
     * WINDOW entry, not by its name. A button that only another form has is never pressed.
     */
    static Element button(FormsSnapshot s, String target) {
        List<Element> all = s.elements();
        int[] form = new int[all.size()]; // for each element, the index of the WINDOW entry it belongs to
        Map<String, Integer> latest = new HashMap<>();
        for (int i = 0; i < form.length; i++) {
            Element e = all.get(i);
            if (e.kind().equals("WINDOW")) latest.put(e.label(), i);
            form[i] = latest.getOrDefault(e.window(), -1);
        }
        String front = front(s);
        int current = -1;
        for (int i = 0; i < form.length && current < 0; i++)
            if (all.get(i).focused() && !all.get(i).kind().equals("WINDOW") && !all.get(i).window().equals("Forms main frame"))
                current = form[i];
        for (int i = 0; i < form.length && current < 0; i++)
            if (all.get(i).kind().equals("WINDOW") && all.get(i).label().equals(front)) current = i;
        Element here = null;
        List<String> elsewhere = new ArrayList<>();
        for (int i = 0; i < form.length; i++) {
            Element e = all.get(i);
            if (!e.kind().equals("BUTTON") || !e.enabled() || e.width() <= 0 || !norm(e.label()).equals(norm(target))) continue;
            if (form[i] == current) here = e;
            else elsewhere.add(e.window());
        }
        if (here == null && !elsewhere.isEmpty())
            throw new IllegalStateException("the form with the cursor has no button " + target + "; it is on " + String.join(", ", elsewhere));
        return here;
    }

    /**
     * The button that creates a record. A mouse click can be lost without a trace, so the agent presses the component
     * itself, and it counts only when the button's window has gone. It is never pressed twice.
     */
    static void create(String target) throws Exception {
        Element button = button(snapshot(), target);
        if (button == null) throw new Problem("no button " + target);
        System.setProperty("forms.agent.act.click", "true");
        // While Forms is creating the record it cannot answer, so the answer to the press proves nothing either way.
        var sent = agent.click(button.window(), button.label(), ordinal(snapshot(), button));
        for (long end = System.currentTimeMillis() + 45_000; System.currentTimeMillis() < end; Thread.sleep(500)) {
            FormsSnapshot now = agent.snapshot().orElse(null);
            if (now == null) continue;
            if (popup(now) != null) return; // reported by the check after this step
            if (now.elements().stream().noneMatch(e -> e.window().equals(button.window()) && e.label().equals(button.label()))) {
                how.add(target + " pressed by the agent; its window closed");
                await();
                return;
            }
        }
        throw new Problem(target + " did not take effect: the window \"" + button.window() + "\" is still open"
                + (sent.ok() ? "" : " (" + sent.why() + ")"));
    }

    /** Every function the Navigator of this responsibility offers, read from its function list. Nothing is opened. */
    static void functions() throws Exception {
        FormsSnapshot s = snapshot();
        if (asksToSave(s)) throw new IllegalStateException(SAVE_QUESTION);
        String front = front(s);
        if (!front.isEmpty() && !front.startsWith("Navigator")) {
            var shown = agent.menu("View > Show Navigator");
            if (!shown.ok()) throw new Problem("the Navigator could not be shown: " + shown.why());
            s = await();
        }
        if (field(s, "Find", 0) == null) Assistant.press("Ctrl+L");
        for (long end = System.currentTimeMillis() + 8000; field(s = await(), "Find", 0) == null; )
            if (System.currentTimeMillis() > end) throw new Problem("Ctrl+L did not open the function list");
        JsonObject found = new JsonObject();
        found.addProperty("responsibility", currentResponsibility(s));
        JsonArray names = new JsonArray();
        names(listRows(s)).forEach(names::add);
        found.add("names", names);
        ui.log("FUNCTIONS " + found);
        Names.saveFunctions(currentResponsibility(s), names(listRows(s)));
        click("Cancel");
    }

    /** The responsibilities this user can switch to, read from the list and saved. The list is then cancelled. */
    static void responsibilities() throws Exception {
        FormsSnapshot s = snapshot();
        if (asksToSave(s)) throw new IllegalStateException(SAVE_QUESTION);
        List<String> rows = names(listRows(switchList()));
        List<String> offered = Names.firstColumn(rows, Names.column(rows));
        if (offered.isEmpty()) {
            ui.log("   the list of responsibilities showed no names");
        } else {
            Names.saveResponsibilities(offered);
            JsonArray all = new JsonArray();
            offered.forEach(all::add);
            ui.log("RESPONSIBILITIES " + all);
        }
        click("Cancel");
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
        lookOver();
        Assistant.press("Ctrl+S");
        did("key", "value", "Commit");
        Element number = null;
        await();
        showNumber();
        for (long end = System.currentTimeMillis() + 10_000; System.currentTimeMillis() < end; ) {
            number = field(await(), numberField, 0);
            if (number == null || !number.text().isBlank()) break;
        }
        if (number != null && number.text().isBlank()) throw new Problem("saved, but the " + numberField + " field is still empty");
        if (number != null) ui.log("   saved, Number " + number.text());
        Shots.screen("save", "after save");
    }

    /** A wrong one of these costs money, so it is read once more before anything is saved. */
    static final String IMPORTANT = "(?i).*(supplier|quantity|price).*";

    /**
     * The agent reads the important values again, because Forms or a later step can change what was right when it was
     * typed. A difference stops the run before saving. A field that is no longer on screen is named, not judged.
     */
    static void verifyImportant() throws Exception {
        Map<String, JsonObject> latest = new LinkedHashMap<>(); // a value entered again replaces the earlier one
        for (JsonObject step : entered)
            if (str(step, "field").matches(IMPORTANT)) latest.put(Shots.name(step), step);
        if (latest.isEmpty()) return;
        Assistant.front();
        FormsSnapshot s = await();
        List<String> wrong = new ArrayList<>(), unread = new ArrayList<>();
        latest.forEach((name, step) -> {
            Element e = field(s, str(step, "field"), line(step));
            // The same label in another window is another field.
            if (e == null || !e.window().equals(Shots.windows.getOrDefault(step, e.window()))) unread.add(name);
            else if (e.kind().equals("CHECK") ? !holdsTick(e, str(step, "value")) : !holds(e.text(), str(step, "value")))
                wrong.add(name + " shows \"" + e.text() + "\" instead of \"" + str(step, "value") + "\"");
        });
        ui.log("[AGENT CHECK] %d of %d important values confirmed before saving".formatted(latest.size() - wrong.size() - unread.size(), latest.size())
                + (unread.isEmpty() ? "" : "; not on screen to re-read: " + String.join(", ", unread)));
        if (!wrong.isEmpty()) throw new Problem("not saved: " + String.join("; ", wrong));
    }

    /** Exact, apart from what Forms does to a value: case, number format, a midnight time, a completed name. */
    static boolean holds(String shown, String wanted) {
        try {
            return Double.parseDouble(shown.replace(",", "")) == Double.parseDouble(wanted.replace(",", ""));
        } catch (NumberFormatException e) {
            return same(shown, wanted) || completed(shown, wanted) || chosen(shown, wanted);
        }
    }

    /** Pictures the form and sets the entered values aside; the model reads them after the last action. */
    static void lookOver() {
        if (entered.isEmpty()) return;
        Shots.screen("save", "form before save");
        Shots.later(entered);
    }

    /** Forms may change case, add decimals or complete a shortened name. */
    static boolean sameValue(String wanted, String shown) {
        try {
            return Double.parseDouble(wanted.replace(",", "")) == Double.parseDouble(shown.replace(",", ""));
        } catch (NumberFormatException e) {
            String a = wanted.toLowerCase().replaceAll("[^a-z0-9]", ""), b = shown.toLowerCase().replaceAll("[^a-z0-9]", "");
            return b.contains(a);
        }
    }

    /** What Order Management's Process Messages window lists, line by line with its counts; null when it is not open. */
    static String processMessages(FormsSnapshot s) {
        List<Element> in = s.elements().stream().filter(e -> e.window().startsWith("Process Messages")).toList();
        if (in.isEmpty()) return null;
        java.util.function.Function<String, List<String>> column = label -> in.stream()
                .filter(e -> e.kind().equals("FIELD") && e.label().equals(label)).map(e -> e.text().strip()).toList();
        List<String> lines = column.apply("Line"), messages = column.apply("Message Text"), said = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++)
            if (!messages.get(i).isEmpty())
                said.add((i < lines.size() && !lines.get(i).isEmpty() ? "line " + lines.get(i) + ": " : "") + messages.get(i));
        return String.join("; ", said) + " (Success " + String.join("", column.apply("Success"))
                + ", Error " + String.join("", column.apply("Error")) + ")";
    }

    /**
     * Presses a button that changes the saved record, such as Book Order, and waits for Forms to say it worked: a
     * message or the Status field holding "done". The message is closed; any other one is left for the person.
     */
    static void pressOnce(String button, String done) throws Exception {
        typed = true;
        showNumber();
        Shots.screen("approve", "before " + button);
        click(button);
        String word = done.toLowerCase(), said = null;
        for (long end = System.currentTimeMillis() + 60_000; System.currentTimeMillis() < end; ) {
            FormsSnapshot now = await();
            String listed = processMessages(now);
            if (listed != null) { // left open: the person reads it, corrects the record and runs this again
                said = listed;
                break;
            }
            said = popup(now);
            Element status = field(now, "Status", 0);
            boolean shown = !word.isEmpty() && status != null && status.text().trim().toLowerCase().equals(word);
            if (said != null && WebHandoff.processing(said)) continue;
            if (said != null) {
                if (word.isEmpty() || !said.toLowerCase().contains(word) || said.toLowerCase().matches("(?s).*\\b(not|cannot|error|failed)\\b.*"))
                    break;
                dismiss();
            } else if (!shown) continue;
            ui.log("   " + button + ": " + (said == null ? "Status is " + done : said));
            outcome(button.toLowerCase().replace(" ", "_"), button, done);
            Shots.screen("approve", "after " + button);
            return;
        }
        unconfirmed = true;
        outcome(button.toLowerCase().replace(" ", "_"), button, "NOT confirmed: check it in Forms");
        throw new Problem(button + " was NOT confirmed" + (said == null ? "" : ". Forms says: " + said)
                + ". Check the record in Forms; do not press it twice");
    }

    static void approval(String name) throws Exception {
        Element shown = button(snapshot(), name);
        click(name);
        if (shown != null) did("click", "window", shown.window(), "label", shown.label());
        else did("other", "about", "click " + name + " (found by sight)");
    }

    static void approve() throws Exception {
        typed = true;
        if (approved) throw new Problem("Approve was already clicked once");
        showNumber();
        FormsSnapshot s = snapshot();
        Element number = field(s, numberField, 0);
        String req = number == null ? "" : number.text();
        Shots.screen("approve", "before approval");
        approval("Approve");
        approved = true;
        approval("OK");
        for (long end = System.currentTimeMillis() + 20_000; System.currentTimeMillis() < end; ) {
            FormsSnapshot now = await();
            Element left = field(now, numberField, 0), status = field(now, "Status", 0);
            // Some forms clear to a blank one after approval; others stay and change their status.
            if (left != null && left.text().isBlank()
                    || status != null && status.text().toLowerCase().matches("(approved|in process|pre-approved).*")) {
                ui.log(record + " " + req + ": APPROVED" + (status == null || status.text().isBlank() ? "" : " (status " + status.text() + ")"));
                // A cleared form shows the default status of a new record, not this one's.
                outcome("status", "Approval", left != null && left.text().isBlank() || status == null || status.text().isBlank()
                        ? "submitted for approval" : status.text());
                Shots.screen("approve", "after approval");
                return;
            }
        }
        // Approve is not clicked again: the person decides.
        outcome("status", "Approval", "NOT confirmed: check it in Forms");
        unconfirmed = true;
        throw new Problem("approval of " + record + " " + req + " was NOT confirmed. Check its status in Forms; do not approve twice");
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

    static final String NEW_WINDOW = "a window \"";

    /**
     * The step an objection is about. Forms often refuses a value only as the cursor leaves it, so until the current
     * step has typed, the value set before is blamed. A window that opened says nothing about that value.
     */
    static JsonObject blame(String said, JsonObject lastSet, JsonObject step) {
        return !typed && lastSet != null && !said.startsWith(NEW_WINDOW) ? lastSet : step;
    }

    /** An open message box, or a window that does not belong to the forms being filled; else null. */
    static String strange(FormsSnapshot s) {
        String said = popup(s);
        if (said != null) return said;
        if (known.isEmpty()) return null;
        sameObjects(windowLines(), knownIds, known);
        follow(windows(s), known, listed(notes));
        return windows(s).stream().filter(w -> !known.contains(w)).findFirst().map(w -> NEW_WINDOW + w + "\" opened").orElse(null);
    }

    static void learn(FormsSnapshot s) {
        known.addAll(windows(s));
        for (String line : windowLines()) knownIds.add(line.split("\t")[1]);
    }

    /**
     * Forms adds text before or after a window's title as its record fills or is queried. A new title is the same window
     * when it keeps the name of a known one that is no longer there, or a name the skill lists for this form. A second
     * window of that name, while the first is still open, is new.
     */
    static void follow(Set<String> now, Set<String> known, List<String> listed) {
        for (String title : now) {
            if (known.contains(title)) continue;
            boolean stillOpen = now.stream().anyMatch(w -> known.contains(w) && sameName(w, title));
            if (listed.stream().anyMatch(title::contains) || !stillOpen && known.stream().anyMatch(old -> sameName(old, title)))
                known.add(title);
        }
    }

    /** A window the agent has given this id before is the same one, whatever it is called now. */
    static void sameObjects(List<String> lines, Set<String> ids, Set<String> known) {
        for (String line : lines) {
            String[] p = line.split("\t", 3);
            if (p.length == 3 && ids.contains(p[1])) known.add(p[2]);
        }
    }

    /**
     * {@code WIN, id, title} lines from the agent; none from an agent loaded before it had the command, and then names
     * decide. The client has no method for it, and only the vision agent is to change, so its own request is called.
     */
    @SuppressWarnings("unchecked")
    static List<String> windowLines() {
        if (agent == null) return List.of();
        try {
            var connect = FormsAgentClient.class.getDeclaredMethod("connect");
            var request = FormsAgentClient.class.getDeclaredMethod("request",
                    Class.forName(FormsAgentClient.class.getName() + "$Connection"), String.class);
            connect.setAccessible(true);
            request.setAccessible(true);
            synchronized (agent) {
                Optional<?> connection = (Optional<?>) connect.invoke(agent);
                if (connection.isEmpty()) return List.of();
                return ((List<String>) request.invoke(agent, connection.get(), "WINDOWS")).stream()
                        .filter(l -> l.startsWith("WIN\t")).toList();
            }
        } catch (ReflectiveOperationException e) {
            return List.of();
        }
    }

    /** A title without what follows the form's name: "Sales Orders (Vision Operations) - [New]" is named by its start. */
    static String formName(String title) {
        return title.split(" - ", 2)[0].strip();
    }

    static boolean sameName(String a, String b) {
        String x = formName(a), y = formName(b);
        return x.length() >= 4 && b.contains(x) || y.length() >= 4 && a.contains(y);
    }

    static final String WINDOWS_HEADING = "## Windows of this form";

    /** The window names a person has said belong to this form, from the skill's notes. */
    static List<String> listed(String notes) {
        List<String> names = new ArrayList<>();
        boolean inside = false;
        for (String line : notes.lines().map(String::strip).toList()) {
            if (line.startsWith("#")) inside = line.equalsIgnoreCase(WINDOWS_HEADING);
            else if (inside && line.startsWith("- ") && line.length() > 2) names.add(line.substring(2).strip());
        }
        return names;
    }

    static String listing(String written, String name) {
        if (listed(written).contains(name)) return written;
        int at = written.indexOf(WINDOWS_HEADING);
        if (at < 0) return (written.strip() + "\n\n" + WINDOWS_HEADING + "\n- " + name).strip() + "\n";
        int body = at + WINDOWS_HEADING.length();
        return written.substring(0, body) + "\n- " + name + written.substring(body);
    }

    /** The person says this window is part of the form: carry on, and keep that in the skill's notes. */
    static void sameWindow(String title) throws java.io.IOException {
        known.add(title);
        Path own = Store.notes(skill);
        String name = formName(title);
        Files.writeString(own, listing(Files.exists(own) ? Files.readString(own) : "", name));
        notes = listing(notes, name);
        ui.log("   saved in the skill's notes: \"" + name + "\" is a window of this form");
    }

    /**
     * A window that opens by itself, such as a flexfield on a refused value, does not say why: the status bar does.
     */
    static String explained(String unexpected) throws Exception {
        return unexpected != null && unexpected.startsWith(NEW_WINDOW) ? withReason(unexpected, statusError()) : unexpected;
    }

    static String withReason(String unexpected, String reason) {
        return reason == null ? unexpected : unexpected + " (" + reason + ")";
    }

    static void check(FormsSnapshot s) throws Exception {
        String said = explained(strange(s));
        if (said != null) throw new Refused(said);
    }

    static void checkStatus() throws Exception {
        String said = statusError();
        if (said != null) throw new Refused(said);
    }

    /**
     * The error on the status bar, or null. A line with a message code is read by the agent and judged by rule, with no
     * model. Anything else (no code, or a Forms client still running an older agent) is taken from the screen and read
     * by the model, only when something is written on it and only once for the same pixels.
     */
    static String statusError() throws Exception {
        String reported = snapshot().elements().stream().filter(e -> e.kind().equals("STATUS")).map(Element::text)
                .collect(java.util.stream.Collectors.joining("\n"));
        var coded = StatusBarMessage.parse(reported);
        if (coded.isPresent() && !coded.get().code().isEmpty()) return statusError(coded.get());
        Assistant.front();
        var line = Assistant.robot.createScreenCapture(new Rectangle(forms.x + 8, forms.y + forms.height - 40, Assistant.win.width - 30, 16));
        return statusError(line);
    }

    /** The same decision on a message the agent read; it is logged when it first shows. */
    static String statusError(StatusBarMessage said) {
        String message = said.code() + ": " + said.text();
        boolean error = said.severity(INFORMATION) != StatusBarMessage.Severity.INFO;
        if (!message.equals(statusShown)) {
            statusShown = message;
            ui.log("   status bar: " + message);
            if (INFORMATION.contains(said.code()) && !StatusBarMessage.DEFAULT_INFO_CODES.contains(said.code()))
                informed.add(message);
        }
        return error ? "status bar: " + message : null;
    }

    static String statusError(java.awt.image.BufferedImage line) throws Exception {
        int[] pixels = line.getRGB(0, 0, line.getWidth(), line.getHeight(), null, 0, line.getWidth());
        if (Arrays.stream(pixels).filter(p -> ((p >> 16 & 255) + (p >> 8 & 255) + (p & 255)) / 3 < 130).count() < 25) return null; // nothing written
        int key = Arrays.hashCode(pixels);
        String found = statusRead.get(key);
        if (found == null) {
            if (!Shots.aiOn()) return null; // message boxes are still seen by the agent
            long since = System.currentTimeMillis();
            var large = new java.awt.image.BufferedImage(line.getWidth() * 2, line.getHeight() * 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var g = large.createGraphics();
            g.drawImage(line, 0, 0, large.getWidth(), large.getHeight(), null);
            g.dispose();
            modelReviews++;
            JsonObject r = Assistant.json(Assistant.chat("You read the message line of an Oracle Forms status bar.",
                    "Copy the text in the image exactly. Reply with ONLY JSON {\"message\":\"the text\",\"error\":true if it reports "
                            + "that something is wrong or was refused, false for a hint or a success message}.", large,
                    Schema.object("message", Schema.text(), "error", Schema.bool())));
            Assistant.took("reading the status bar", since);
            String message = str(r, "message").strip();
            var coded = StatusBarMessage.parse(message); // FRM-, APP- and ORA- codes decide by rule, not by the model
            boolean error = coded.map(m -> m.severity(INFORMATION) != StatusBarMessage.Severity.INFO).orElse(str(r, "error").equals("true"));
            if (coded.isPresent() && INFORMATION.contains(coded.get().code()) && !StatusBarMessage.DEFAULT_INFO_CODES.contains(coded.get().code()))
                informed.add(message);
            found = error ? "status bar: " + message : "";
            ui.log("   status bar: " + message);
            reviewed(error ? "warn" : "info", "Status bar read", since, message + (error ? " (an error)" : " (information only)"));
            statusRead.put(key, found);
        }
        return found.isEmpty() ? null : found;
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
        Shots.screen("failure", "when the step failed: " + describe(step));
    }

    static String said = ""; // what the last review found, when it gave no steps

    /**
     * Forms objected: the vision review tries first, unattended too, and the person is asked only when it has no way
     * on. An empty answer is not one here, as Forms has said something is wrong. Returns as Stuck.options does.
     */
    static int objected(String goal, JsonObject blamed, JsonObject current, String problem, Deque<JsonObject> todo,
                        boolean giveUp) throws Exception {
        List<JsonObject> fix = null;
        said = "";
        if (problem.contains(NEW_WINDOW)) // what the title check saw, should it be wrong again
            ui.log("   windows now: " + snapshot().elements().stream().filter(e -> e.kind().equals("WINDOW"))
                    .map(e -> "\"%s\" at %d,%d %dx%d".formatted(e.label(), e.x(), e.y(), e.width(), e.height()))
                    .collect(java.util.stream.Collectors.joining("; ")) + " | known: " + known);
        if (!Assistant.stop && !Stuck.guarded(blamed)) { // what creates, saves or approves is never tried again
            ui.log("   " + problem);
            fix = review(goal, blamed, problem, todo, giveUp);
        }
        if (fix == null || fix.isEmpty()) return Stuck.options(blamed, current, problem + said, todo);
        int pushed = fix.size();
        if (current != null && current != blamed) { // it runs again after the correction
            todo.addFirst(current);
            pushed++;
        }
        for (int i = fix.size() - 1; i >= 0; i--) todo.addFirst(fix.get(i));
        return pushed;
    }

    /**
     * Vision as reviewer, only when the program could not do a step: it may correct the way there. It does not ask.
     * The steps to run instead of the failed one; null ends the run.
     */
    static List<JsonObject> review(String goal, JsonObject step, String problem, Deque<JsonObject> rest, boolean giveUp) throws Exception {
        said = "";
        if (!Shots.aiOn()) return null; // the person is offered the choices instead
        ui.status("Vision is reviewing the problem");
        modelReviews++;
        long since = System.currentTimeMillis();
        Review.Answer r;
        try {
            r = Review.ask(goal, step, problem, rest.toString(), view(snapshot(), true), notes, entered, Assistant.shot(900 + modelReviews));
        } catch (Exception e) { // the person is offered the choices instead
            ui.log("[VISION REVIEW] could not run: " + e.getMessage());
            reviewed("warn", "Failed step review", since, "could not run: " + e.getMessage());
            return null;
        }
        ui.log("[VISION REVIEW] " + r.diagnosis());
        reviewed(r.refused() != null || !r.ask().isEmpty() ? "warn" : "info", "Failed step review", since, r.diagnosis());
        report.add("[VISION REVIEW] " + r.diagnosis());
        if (r.refused() != null) {
            ui.log("   not used: " + r.refused());
            said = ". " + r.diagnosis();
            return null;
        }
        // "Already complete" is believed only when the field itself holds the value.
        if (r.steps().isEmpty() && str(step, "op").equals("set")) {
            Element e = field(snapshot(), str(step, "field"), line(step));
            if (e == null || !holds(e.text(), filled(str(step, "value")))) {
                said = ". " + r.diagnosis();
                return null;
            }
        }
        if (r.ask().isEmpty() && !giveUp) {
            Fixes.tried(step, r.steps());
            return r.steps();
        }
        said = ". " + r.diagnosis() + (r.ask().isEmpty() ? "" : " " + r.ask());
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
        Assistant.took("waiting for Forms", since);
        return last;
    }

    /**
     * Waits after a value is left, while Forms validates it and fills in other fields. That can start late, so two
     * equal snapshots are not enough: the screen must stay the same, with no busy cursor, for a quiet time.
     */
    static FormsSnapshot defaulted() throws Exception {
        long since = System.currentTimeMillis(), quiet = since;
        long needed = com.centroid.testautomation.core.config.ConfigManager.getInstance().getInt("assistant.defaulting.quiet.millis", 1500);
        FormsSnapshot last = snapshot();
        while (System.currentTimeMillis() - quiet < needed && System.currentTimeMillis() - since < 30_000) {
            Thread.sleep(250);
            var cursors = agent.cursors(); // absent with an older agent in Forms: the snapshots alone decide then
            boolean busy = cursors.isPresent() && (cursors.get().isEmpty() || cursors.get().contains("Wait Cursor"));
            FormsSnapshot now = snapshot();
            if (busy || !now.elements().equals(last.elements())) quiet = System.currentTimeMillis();
            last = now;
        }
        Assistant.took("waiting for Forms", since);
        return last;
    }

    static String norm(String label) {
        // Forms names the first field entered on a tab page "Main tab page Qty": the same column as "Qty".
        return plainLabel(label).toLowerCase().replaceAll("\\brequired\\b|\\.\\.\\.", "").trim();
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
        // A tick box is meant only when its whole name is given, so that "Quantity" never ticks "Show Quantity".
        if (hits.isEmpty()) {
            List<Element> boxes = s.elements().stream().filter(e -> e.kind().equals("CHECK") && norm(e.label()).equals(want)).toList();
            List<Element> near = boxes.stream().filter(e -> e.window().equals(front)).toList();
            hits = near.isEmpty() ? boxes : near;
        }
        // Never for "header x" or "line x": that would take another window's plain x while the form is not open.
        if (hits.isEmpty() && !want.matches("(header|line) .*"))
            hits = all.stream().filter(e -> want.endsWith(" " + norm(e.label())) || norm(e.label()).endsWith(" " + want)).toList();
        if (hits.stream().map(e -> e.window() + "|" + norm(e.label())).distinct().count() != 1) return null;
        List<Element> rows = column(hits);
        int row = Math.max(line, 1) - 1;
        return row < rows.size() ? rows.get(row) : null;
    }

    /** Top to bottom. Two columns of one heading side by side are not two rows: the left one is taken. */
    static List<Element> column(List<Element> hits) {
        List<Element> sorted = hits.stream().sorted(Comparator.comparingInt(Element::y).thenComparingInt(Element::x)).toList();
        boolean sideBySide = sorted.stream().anyMatch(a -> sorted.stream().anyMatch(b -> a.y() == b.y() && a.x() != b.x()));
        return sideBySide ? sorted.stream().filter(e -> e.x() == sorted.getFirst().x()).toList() : sorted;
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
        Assistant.front();
        Robot robot = Assistant.robot;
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
                byLabel.computeIfAbsent(plainLabel(e.label()), k -> new ArrayList<>()).add(e);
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

    /** The field's own name: the one with the cursor in a tab page is announced as "Main tab page Customer". */
    static String plainLabel(String label) {
        return FormsSnapshot.baseLabel(label).replaceFirst("(?i)^.*\\btab page\\s+", "");
    }

    /** Windows, fields and buttons for the model; a grid column is listed once. Values only when asked. */
    static String view(FormsSnapshot s, boolean values) {
        Map<String, String> lines = new LinkedHashMap<>();
        for (Element e : s.elements()) {
            if (!e.kind().matches("FIELD|LIST|BUTTON|CHECK") || norm(e.label()).isEmpty()) continue;
            lines.merge(e.window() + ": " + e.kind().toLowerCase() + " '" + FormsSnapshot.baseLabel(e.label()) + "'",
                    (values && !e.text().isBlank() ? " = \"" + (e.kind().equals("CHECK") ? e.text().equals("true") ? "yes" : "no" : e.text()) + "\"" : "") + (e.focused() ? " (cursor)" : ""), String::concat);
        }
        StringBuilder b = new StringBuilder("Windows: " + String.join(", ", s.windows()) + "\n");
        lines.forEach((k, v) -> b.append(k).append(v).append('\n'));
        return b.toString();
    }

    static int line(JsonObject step) {
        return step.has("line") && !step.get("line").isJsonNull() ? step.get("line").getAsInt() : 0;
    }

    static String str(JsonObject o, String name) {
        return Assistant.str(o, name);
    }

    static String describe(JsonObject s) {
        return switch (str(s, "op")) {
            case "set" -> "set " + str(s, "field") + (line(s) > 0 ? " (line " + line(s) + ")" : "") + " = \"" + str(s, "value") + "\"";
            case "open" -> "open " + str(s, "name");
            case "expect" -> "check " + str(s, "field") + (line(s) > 0 ? " (line " + line(s) + ")" : "") + " shows \"" + str(s, "value") + "\"";
            case "button" -> "Click " + str(s, "button");
            case "pointer" -> str(s, "gesture") + " at " + str(s, "x") + "," + str(s, "y")
                    + (str(s, "toX").isEmpty() ? "" : " to " + str(s, "toX") + "," + str(s, "toY"));
            case "scroll" -> "scroll " + str(s, "direction") + " " + str(s, "notches") + " at " + str(s, "x") + "," + str(s, "y");
            case "upload" -> "upload " + str(s, "value");
            case "webpage" -> str(s, "button") + " page" + (!str(s, "at").isEmpty() ? " for line " + str(s, "at") : line(s) > 0 ? " for row " + line(s) : "")
                    + ": " + (str(s, "value").isEmpty() ? "defaults" : str(s, "value"));
            default -> (str(s, "op") + " " + str(s, "target") + str(s, "key") + str(s, "path") + str(s, "field")).trim();
        };
    }
}
