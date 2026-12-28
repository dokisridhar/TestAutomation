import com.google.gson.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import javax.swing.*;

/**
 * Drives an Oracle Forms applet from a plain-language task with a local Ollama vision model only:
 * no Forms agent, no OCR. The model plans, picks each action, finds targets and checks the result.
 */
public class VisionAgent {
    static final int MAX_ACTIONS = 70;
    static String model = "gemma4:31b-mlx", ollama = "http://localhost:11434/api/chat", pid;
    static Rectangle win = new Rectangle(0, 28, 1025, 876);
    static Robot robot;
    static Path out;
    static volatile boolean stop;
    static boolean unattended; // nobody is there to answer: a question ends the run
    static Progress progress;
    static final Map<String, Long> spent = new LinkedHashMap<>(); // milliseconds by activity, for the summary
    static String result = "", number = ""; // outcome of the approval and the requisition it is about
    static final HttpClient http = HttpClient.newHttpClient();

    public static void main(String[] args) throws Exception {
        Path home = Path.of("tools/vision-agent"), task = null;
        boolean dry = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--pid" -> pid = args[++i];
                case "--width" -> win.width = Integer.parseInt(args[++i]);
                case "--model" -> model = args[++i];
                case "--dry-run" -> dry = true;
                default -> task = Path.of(args[i]);
            }
        }
        if (pid == null || task == null) throw new IllegalArgumentException("usage: --pid <forms pid> [--width n] [--dry-run] <task file>");
        String goal = Files.readString(task), skills = Files.readString(Store.notes("forms")) + "\n" + Files.readString(Store.notes("requisitions"));
        out = Path.of("target/vision-agent", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(out);
        robot = new Robot();
        Progress ui = progress = new Progress();
        long begun = System.currentTimeMillis();
        try {
            run(goal, skills, ui, dry);
        } catch (Exception e) {
            ui.log("STOPPED: " + e.getMessage());
        }
        long total = System.currentTimeMillis() - begun;
        ui.log("Time: %.0f s in total".formatted(total / 1000.0));
        spent.forEach((what, ms) -> ui.log("   %s: %.0f s".formatted(what, ms / 1000.0)));
        ui.log("   other: %.0f s".formatted((total - spent.values().stream().mapToLong(Long::longValue).sum()) / 1000.0));
        if (!result.isEmpty()) ui.log(result);
        ui.status(result.isEmpty() ? "Finished. Log: " + out : result);
        if (!dry) Thread.sleep(20_000);
        System.exit(0);
    }

    static void run(String goal, String skills, Progress ui, boolean dry) throws Exception {
        ui.status("Planning with " + model);
        JsonObject planned = json(chat("You turn a user's instruction into a short numbered plan for an Oracle Forms window. Follow the skill.\n\n" + skills,
                "Instruction:\n" + goal + "\nReply with ONLY JSON {\"steps\":[\"...\"]}.", null, Schema.object("steps", Schema.list(Schema.text()))));
        List<String> plan = new ArrayList<>();
        planned.getAsJsonArray("steps").forEach(s -> plan.add(s.getAsString()));
        ui.plan(plan);

        String system = "You operate an Oracle Forms window using only the screenshot. Follow the skill.\n\n" + skills + """

                Reply with ONLY one JSON object, the single next action:
                {"step":<plan step number>,"why":"short","action":"key|type|fill|pick|click|doubleclick|menu|read|ask|done",
                 "key":"e.g. Tab or Ctrl+S","target":"the field, button or row, described so it can be found","text":"text to type, menu path like File>Switch Responsibility, or question","header":true|false,
                 "column":"column heading, when text is typed into a row of a table; else empty","row":1}
                header is true when a type action goes into a field in the header of a form (above the lines); the program clicks that field first.
                The program does not press Tab after typing. Do not press Tab just to leave a field you filled: clicking the next field or cell validates it.
                fill puts a complete value into a field that has a list of values (give target as the field label, or column and row for a line, and text): the program clicks the field, types, presses Tab and stops the run if Forms does not accept the value.
                pick chooses a row in an open list of values (target is the text of the row): the program clicks the row and then OK, so send no separate clicks.
                The history says where the cursor is now. Choose the next action from that field: do not press a key to reach a field or block the cursor is already in.
                To type into a row of a table (the lines), always give column and row; the program clicks that cell first, so send no separate click.
                Any other type enters text where the cursor is now; target names that field. read returns the value of target.
                done only when every step of the plan is complete and visible on screen.""";
        // The task and plan never change, so they go here, where Ollama can reuse them from its cache.
        StringBuilder task = new StringBuilder("\n\nInstruction:\n" + goal + "\nPlan:\n");
        for (int i = 0; i < plan.size(); i++) task.append(i + 1).append(". ").append(plan.get(i)).append('\n');
        system += task;
        List<String> history = new ArrayList<>(), recent = new ArrayList<>();
        boolean approved = false;
        int tabs = 0; // Tab presses since anything else was done
        JsonObject cursor = look(0, "none, this is the screen before the first action");
        ui.log("   " + where(cursor));
        history.add("before the first action, " + where(cursor));
        long started = System.currentTimeMillis(), last = started;
        for (int n = 1; n <= MAX_ACTIONS && !stop; n++) {
            long now = System.currentTimeMillis();
            ui.log("   [%.0f s, total %.0f s]".formatted((now - last) / 1000.0, (now - started) / 1000.0));
            last = now;
            ui.status("Action " + n + ": thinking");
            StringBuilder user = new StringBuilder("What happened so far (oldest first):\n");
            // Only the latest entries in full; of older ones just the action, so finished steps are not repeated.
            for (int i = 0; i < history.size(); i++) {
                String h = history.get(i);
                int end = h.indexOf(" -> OK. ");
                user.append("- ").append(i < history.size() - 8 && end > 0 ? h.substring(0, end) + " -> OK" : h).append('\n');
            }
            boolean look = n == 1 || !cursor.has("ok") || !cursor.get("ok").getAsBoolean() || !str(cursor, "popup").isEmpty()
                    || !str(cursor, "error").isEmpty() || str(cursor, "field").equalsIgnoreCase("unknown")
                    || (!history.isEmpty() && history.getLast().matches("(?s)(REFUSED|NOT |asked ).*|.*NOT DONE.*"));
            JsonObject a = decide(system, user.toString(), look ? shot(n) : null);
            // Finishing or asking is never decided without seeing the screen.
            if (!look && str(a, "action").matches("done|ask")) a = decide(system, user.toString(), shot(n));
            String action = str(a, "action"), key = str(a, "key"), target = str(a, "target"), text = str(a, "text");
            // A small model may name the key as the action: {"action":"Tab"}.
            if (action.matches("(?i)tab|enter|esc|up|down|pageup|pagedown|f\\d{1,2}|((ctrl|shift|alt)\\+)+\\w+")) {
                key = action;
                action = "key";
            }
            // The Tab that goes with fill is for fields like Supplier. In the header and lines, clicking the next field validates.
            if (action.equals("fill") && (!str(a, "column").isEmpty() || headerField(a, target))) action = "type";
            String did = switch (action) {
                case "key" -> "key " + key;
                case "type", "fill" -> action + " \"" + text + "\" in " + (target.isEmpty() ? str(a, "column") : target);
                case "menu" -> "menu " + text;
                default -> action + " " + (target.isEmpty() ? text : target);
            };
            ui.step(a.has("step") ? a.get("step").getAsInt() : 0);
            ui.log(n + ". " + did + "   (" + str(a, "why") + ")");
            if (dry) return;

            recent.add(did);
            if (recent.size() > 6) recent.removeFirst();
            // Tab is exempt from the repeat guard, so a model hunting for a field with it needs its own limit.
            if (action.equals("key") && key.equalsIgnoreCase("Tab")) tabs++;
            else if (action.matches("type|fill|pick|click|doubleclick|menu")) tabs = 0;
            if (tabs > 12) {
                action = "ask";
                text = "I keep pressing Tab and have not reached the field. What should I do?";
                tabs = 0;
            } else if (tabs > 10) {
                history.add("REFUSED: Tab was pressed 10 times in a row without entering anything. Click the field you need directly.");
                ui.log("   refused: too many Tabs in a row, click the field instead");
                continue;
            }
            if (!key.equalsIgnoreCase("Tab") && Collections.frequency(recent, did) >= 3) {
                action = "ask";
                text = "I have tried \"" + did + "\" three times. What should I do?";
            }
            if (action.equals("done")) {
                if (approved && result.isEmpty()) result = outcome(n);
                ui.log("The model reports the task is complete.");
                return;
            }
            if (action.equals("ask")) {
                String answer = ui.ask(text);
                history.add("asked the user: " + text + " -> user said: " + answer);
                recent.clear();
                continue;
            }
            if (action.equals("read")) {
                String value = str(json(chat("Read values from the screenshot exactly. Do not guess.",
                        "What is the value of " + target + "? Reply ONLY JSON {\"value\":\"...\"}, empty if blank.", shot(n),
                        Schema.object("value", Schema.text()))), "value");
                ui.log("   read: " + value);
                history.add("read " + target + " = \"" + value + "\"");
                continue;
            }
            boolean approveClick = action.endsWith("click") && target.toLowerCase().contains("approve");
            if (approveClick && approved) {
                history.add("REFUSED: Approve was already clicked once. Do not click it again.");
                ui.log("   refused: Approve was already clicked");
                continue;
            }
            // A save creates a real record, so the person checks the form first, including tabs not on screen.
            boolean save = action.equals("key") && key.replace(" ", "").equalsIgnoreCase("Ctrl+S")
                    || (action.equals("menu") && text.toLowerCase().contains("save"))
                    || (action.endsWith("click") && target.toLowerCase().contains("save"));
            if (save) {
                String typed = String.join("; ", history.stream().filter(h -> h.matches("(?s)(type|fill) .*") && !h.contains(" -> NOT DONE: ")).map(h -> h.substring(0, h.indexOf(" -> "))).toList());
                String check = str(json(chat("Read values from the screenshot exactly. Do not guess.",
                        "Instruction:\n" + goal + "\nThe program already entered: " + typed
                        + "\nThe lines scroll sideways, so an entered value whose column is off screen, such as Item, is not a difference. "
                        + "Forms fills other fields itself (the item's description, category, unit, defaults); those are not differences."
                        + "\nList every filled field visible on the form with its value, then anything that differs from "
                                + "the instruction or was not asked for. Reply ONLY JSON {\"values\":\"...\",\"differences\":\"... or none\"}.", shot(n),
                        Schema.object("values", Schema.text(), "differences", Schema.text()))), "differences");
                String answer = ui.ask("About to save. Please check the form, including the other line tabs.\nEntered: " + typed
                        + "\nThe model sees these differences: " + check + "\nType yes to save, or say what to fix.");
                if (!answer.trim().equalsIgnoreCase("yes")) {
                    history.add("NOT SAVED. asked the user to confirm the save -> user said: " + answer);
                    recent.clear();
                    continue;
                }
            }
            if (action.matches("type|fill") && text.isEmpty()) {
                history.add("REFUSED: type with no text. Put the value from the instruction in \"text\".");
                ui.log("   refused: nothing to type");
                continue;
            }
            // Clicking the header field that already has the cursor changes nothing, and a model can repeat it for ever.
            if (action.equals("click") && str(cursor, "area").equalsIgnoreCase("header")
                    && target.toLowerCase().replaceAll("\\b(the|header|field|text box)\\b", "").trim().equalsIgnoreCase(str(cursor, "field"))) {
                history.add("REFUSED: " + did + ". The cursor is already in that field, so this click step is complete. Go on to the next step: type the value.");
                ui.log("   refused: the cursor is already there");
                continue;
            }
            // Next Block from a line leaves the lines: in Requisitions it opens Distributions.
            if (action.equals("key") && key.replace(" ", "").equalsIgnoreCase("Shift+PageDown") && str(cursor, "area").equalsIgnoreCase("lines")) {
                history.add("REFUSED: " + did + ". The cursor is already in the lines; " + where(cursor) + ". Click the field you need, or Tab along this row.");
                ui.log("   refused: the cursor is already in the lines");
                continue;
            }
            String notDone = "target not found or unknown action";
            boolean fill = action.equals("fill");
            String errorBefore = str(cursor, "error");
            boolean popupExpected = opensOrClosesWindow(action, key, target);
            BufferedImage before = popupExpected ? shot(0) : null;
            boolean sent = switch (action) {
                case "key" -> { press(key); yield true; }
                case "type", "fill" -> {
                    // A form that has just opened may not have the keyboard, and the cursor may be in another header field.
                    if (headerField(a, target)) {
                        if (!click(headerBox(target), 1, ui)) yield false;
                        settle();
                    }
                    // In a popup, Forms can pick the only match and open the form before the whole text is typed.
                    boolean popupOpen = str(cursor, "area").equalsIgnoreCase("dialog") || !str(cursor, "popup").isEmpty();
                    // Clicking the cell is more dependable than trusting where the model thinks the cursor is.
                    String column = str(a, "column");
                    if (!popupOpen && !column.isEmpty() && !headerField(a, target)) {
                        boolean found = click(cell(column, str(a, "row")), 1, ui);
                        for (int t = 1; !found && t <= 8 && !stop && str(cursor, "area").equalsIgnoreCase("lines"); t++) {
                            ui.log("   Tab " + t + " to bring column " + column + " into view");
                            press("Tab");
                            settle();
                            found = click(cell(column, str(a, "row")), 1, ui);
                        }
                        if (!found) {
                            recent.removeLast();
                            notDone = "column " + column + " is not on screen. Press Tab to scroll the row until its heading shows, then type again.";
                            yield false;
                        }
                        settle();
                    } else if (fill && !headerField(a, target)) {
                        if (!click("the text box to the right of the label '" + target.replaceAll("(?i)\\s*field$", "") + "'", 1, ui)) yield false;
                        settle();
                    }
                    boolean mayOpenForm = (str(cursor, "popup") + " " + str(cursor, "window")).matches("(?i).*(function|navigator).*");
                    int typed = type(text, popupOpen && mayOpenForm);
                    if (typed < text.length()) {
                        did += " (only \"" + text.substring(0, typed) + "\" was typed: the window changed, so typing stopped. Do not type the rest.)";
                        ui.log("   typing stopped after \"" + text.substring(0, typed) + "\": the window changed");
                    } else if (fill) {
                        press("Tab"); // Forms validates the value on leaving the field
                    }
                    yield true;
                }
                case "pick" -> {
                    if (!click("the row '" + target + "' in the list of values window", 1, ui)) yield false;
                    settle();
                    before = shot(0); // the OK click is what closes the window, not the row click
                    yield click("the OK button of the list of values window", 1, ui);
                }
                case "click" -> click(target, 1, ui);
                case "doubleclick" -> click(target, 2, ui);
                case "menu" -> menu(text, ui);
                default -> false;
            };
            if (!sent) {
                ui.log("   NOT DONE: " + notDone);
                history.add(did + " -> NOT DONE: " + notDone);
                continue;
            }
            approved |= approveClick;
            if (before != null) awaitChange(before);
            settle();
            cursor = look(n, did);
            String popup = str(cursor, "popup"), error = str(cursor, "error");
            boolean ok = cursor.has("ok") && cursor.get("ok").getAsBoolean();
            String seen = (ok ? "OK. " : "NOT AS EXPECTED. ") + str(cursor, "observed") + (popup.isEmpty() ? "" : " Popup: " + popup) + (error.isEmpty() ? "" : " ERROR: " + error);
            ui.log("   " + seen);
            ui.log("   " + where(cursor));
            history.add(did + " -> " + seen + " Now " + where(cursor) + ".");
            // A value Forms rejects leaves a message or opens the list of values; nothing after it can be trusted.
            if (fill && (!popup.isEmpty() || !error.isEmpty() && !error.equals(errorBefore))) {
                result = "FAILED: " + did + " was not accepted. " + (error.isEmpty() ? "A window opened: " + popup : error);
                ui.log(result);
                return;
            }
            var approving = java.util.regex.Pattern.compile("Approve Document\\D*(\\d+)").matcher(popup + " " + str(cursor, "window"));
            if (approving.find()) number = approving.group(1);
            // Read the result while it is on screen, and again until the form is seen to have cleared.
            if (approved && !approveClick && !result.contains(": APPROVED")) {
                result = outcome(n);
                ui.log("   " + result);
                history.add(result);
            }
        }
        ui.log(stop ? "Stopped by the user." : "Stopped: reached " + MAX_ACTIONS + " actions.");
    }

    static JsonObject decide(String system, String user, BufferedImage image) throws Exception {
        String last = image == null ? "You have no screenshot; rely on the history." : "The screenshot is the screen now.";
        JsonObject s = Schema.text();
        return json(chat(system, user + "\n" + last + " What is the next action?", image, Schema.object("step", Schema.number(), "why", s,
                "action", Schema.oneOf("key", "type", "fill", "pick", "click", "doubleclick", "menu", "read", "ask", "done"),
                "key", s, "target", s, "text", s, "header", Schema.bool(), "column", s, "row", Schema.number())));
    }

    static final String LOOK_SYSTEM = "You check an Oracle Forms window after an action. Report only what is visible, not what the action should have done. "
            + "Find the input cursor: a thin vertical line inside one field, or text highlighted as selected. A yellow field is only a required field, "
            + "and a dark blue marker is only the current record. Name the field that has the cursor. For a table, name the column from the heading "
            + "straight above that field; otherwise use the label to its left. If you see no cursor and no highlight, the field is unknown; do not guess. "
            + "Then look for popup windows, dialogs, list of values windows, and error or FRM-/APP- messages, including the status bar at the bottom. "
            + "A save worked if the status bar says Transaction complete or the record number is now filled. "
            + "A requisition stays Incomplete until it is approved; that is not an error.";
    static final String LOOK_USER = "Reply ONLY JSON {\"window\":\"title of the active window\",\"area\":\"header|lines|below lines|dialog|menu|unknown\","
            + "\"field\":\"label or column heading of the field with the cursor, or unknown\",\"value\":\"its text, empty if blank\",\"ok\":true|false,"
            + "\"popup\":\"title or empty\",\"error\":\"message or empty\",\"observed\":\"one sentence\"}. "
            + "ok is false if the action had no visible effect or caused an error.";

    /** One look after an action: what happened, and where the cursor is now. */
    static JsonObject look(int n, String did) throws Exception {
        String question = "Action performed: " + did + "\n" + LOOK_USER;
        BufferedImage image = shot(n);
        long taken = System.currentTimeMillis();
        JsonObject seen = json(chat(LOOK_SYSTEM, question, image, lookSchema()));
        if (!str(seen, "field").isEmpty() && !str(seen, "field").equalsIgnoreCase("unknown")) return seen;
        // The cursor blinks every half second, so the second picture is taken in the other half of the blink.
        front();
        robot.delay((int) Math.floorMod(500 - (System.currentTimeMillis() - taken), 1000L));
        image = robot.createScreenCapture(win);
        if (n > 0) ImageIO.write(image, "png", out.resolve("%03d.png".formatted(n)).toFile());
        return json(chat(LOOK_SYSTEM, question, image, lookSchema()));
    }

    static JsonObject lookSchema() {
        JsonObject s = Schema.text();
        return Schema.object("window", s, "area", Schema.oneOf("header", "lines", "below lines", "dialog", "menu", "unknown"),
                "field", s, "value", s, "ok", Schema.bool(), "popup", s, "error", s, "observed", s);
    }

    static String where(JsonObject c) {
        return "the cursor is in field '" + str(c, "field") + "' (" + str(c, "area") + ") of window '" + str(c, "window")
                + "', holding '" + str(c, "value") + "'";
    }

    /** A requisition that was approved leaves a blank form behind; otherwise it stays on screen with its status. */
    static String outcome(int n) throws Exception {
        JsonObject f = json(chat("Read values from the screenshot exactly. Do not guess.", OUTCOME_USER, shot(n), Schema.object(
                "number", Schema.text(), "description", Schema.text(), "status", Schema.text(), "dialog", Schema.text(), "message", Schema.text())));
        String dialog = str(f, "dialog"), status = str(f, "status"), message = str(f, "message");
        boolean cleared = dialog.isEmpty() && str(f, "number").isEmpty() && str(f, "description").isEmpty() && status.equalsIgnoreCase("Incomplete");
        String which = "Requisition " + (number.isEmpty() ? str(f, "number") : number);
        if (cleared) return which + ": APPROVED (the form cleared to a blank requisition)";
        return which + ": NOT APPROVED, status '" + status + "'" + (dialog.isEmpty() ? "" : ", open window '" + dialog + "'")
                + (message.isEmpty() ? "" : ", message: " + message);
    }

    static final String OUTCOME_USER = "Reply ONLY JSON {\"number\":\"text in the Number field of the header, empty if blank\","
            + "\"description\":\"text in the header Description field, empty if blank\",\"status\":\"text in the Status field\","
            + "\"dialog\":\"title of an open popup or dialog window, or empty\",\"message\":\"error message, FRM- or APP- text, or empty\"}.";

    static boolean headerField(JsonObject action, String target) {
        String t = target.toLowerCase();
        if (t.matches(".*\\b(lines?|column)\\b.*") && !t.contains("header")) return false;
        return str(action, "header").equals("true") || t.contains("header") || t.contains("description");
    }

    static String cell(String column, String row) {
        return "the text box in line " + (row.isEmpty() ? "1" : row) + " of the table, directly below the column heading '" + column + "'";
    }

    static String headerBox(String target) {
        if (target.toLowerCase().contains("description")) return "the text box to the right of the label 'Description' in the top header "
                + "of the form window, below Number (not the Description column of the lines)";
        return "the text box of this field in the top header of the form window, not a column of the lines: " + target;
    }

    // ---- model ----

    static boolean useAi = true; // "Use AI" on the page; off means no model call, even with the server running

    static final int CONTEXT = 16384, REPLY = 2048;

    static String chat(String system, String user, BufferedImage image, boolean asJson) throws Exception {
        JsonElement format = asJson ? new JsonPrimitive("json") : null;
        return request(system, user, image, format);
    }

    /** A reply held to the schema (see Schema.java). */
    static String chat(String system, String user, BufferedImage image, JsonObject schema) throws Exception {
        return request(system, user, image, schema);
    }

    private static String request(String system, String user, BufferedImage image, JsonElement format) throws Exception {
        if (!useAi) throw new IllegalStateException("AI is turned off (Use AI is not ticked)");
        JsonObject s = new JsonObject(), u = new JsonObject(), body = new JsonObject(), options = new JsonObject();
        s.addProperty("role", "system");
        s.addProperty("content", system);
        u.addProperty("role", "user");
        u.addProperty("content", user);
        if (image != null) {
            var png = new ByteArrayOutputStream();
            ImageIO.write(image, "png", png);
            JsonArray images = new JsonArray();
            images.add(Base64.getEncoder().encodeToString(png.toByteArray()));
            u.add("images", images);
        }
        JsonArray messages = new JsonArray();
        messages.add(s);
        messages.add(u);
        options.addProperty("temperature", 0);
        options.addProperty("num_ctx", CONTEXT);
        options.addProperty("num_predict", REPLY);
        body.addProperty("model", model);
        body.addProperty("stream", false);
        body.addProperty("think", false);
        if (format != null) body.add("format", format);
        body.add("options", options);
        body.add("messages", messages);
        var request = HttpRequest.newBuilder(URI.create(ollama)).timeout(java.time.Duration.ofMinutes(3))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        long sent = System.currentTimeMillis();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        took(system.startsWith("You operate") ? "model choosing the next action" : system.equals(LOOK_SYSTEM) ? "model checking the result"
                : system.startsWith("You find") ? "model finding where to click" : system.startsWith("You turn") ? "model planning" : "model reading values", sent);
        if (response.statusCode() != 200) throw new IOException("Ollama " + response.statusCode() + ": " + response.body());
        JsonObject reply = JsonParser.parseString(response.body()).getAsJsonObject();
        // A reply cut off at the limit can still parse, as a shorter plan than was meant.
        if (str(reply, "done_reason").equals("length"))
            {
            String cut = str(reply.getAsJsonObject("message"), "content");
            throw new IOException("the model's reply was cut off at " + REPLY + " tokens, so it was not used; it ended: "
                    + cut.substring(Math.max(0, cut.length() - 200)).replaceAll("\\s+", " "));
        }
        // Some model builds ignore num_ctx; for those that keep to it, the start of a longer prompt is dropped silently.
        int prompt = reply.has("prompt_eval_count") ? reply.get("prompt_eval_count").getAsInt() : 0;
        if (prompt > CONTEXT * 3 / 4) {
            String warning = "WARNING: the prompt was " + prompt + " tokens, near or over the " + CONTEXT + " the program asks for";
            if (progress != null && out != null) progress.log(warning);
            else System.out.println(warning);
        }
        return reply.getAsJsonObject("message").get("content").getAsString();
    }

    static void took(String what, long since) {
        spent.merge(what, System.currentTimeMillis() - since, Long::sum);
    }

    static JsonObject json(String s) {
        int from = s.indexOf('{'), to = s.lastIndexOf('}');
        if (from < 0 || to < from) throw new IllegalStateException("model did not return JSON: " + s);
        return JsonParser.parseString(s.substring(from, to + 1)).getAsJsonObject();
    }

    static String str(JsonObject o, String name) {
        JsonElement e = o.get(name);
        return e == null || e.isJsonNull() ? "" : e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }

    /** Centre of the target in screen coordinates, or null. gemma returns box_2d [ymin,xmin,ymax,xmax] on 0-1000. */
    static Point locate(String target) throws Exception {
        String reply = chat("You find controls in a screenshot.", "Point to this in the screenshot: " + target
                + ". Return JSON [{\"box_2d\":[ymin,xmin,ymax,xmax]}] normalized 0-1000. If it is not visible, return [].", shot(0), false);
        var m = java.util.regex.Pattern.compile("\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*]").matcher(reply);
        if (!m.find()) return null;
        int y = (Integer.parseInt(m.group(1)) + Integer.parseInt(m.group(3))) / 2;
        int x = (Integer.parseInt(m.group(2)) + Integer.parseInt(m.group(4))) / 2;
        return new Point(win.x + x * win.width / 1000, win.y + y * win.height / 1000);
    }

    // ---- screen, mouse, keyboard ----

    static String sh(String... command) throws Exception {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String s = new String(p.getInputStream().readAllBytes()).trim();
        p.waitFor();
        return s;
    }

    /** Brings Forms to the front; if that fails, waits for the person, so the run and its entries are not lost. */
    static void front() throws Exception {
        String ask = "tell application \"System Events\" to unix id of first process whose frontmost is true";
        if (sh("osascript", "-e", ask).equals(pid)) return;
        for (int tries = 1; ; tries++) {
            sh("osascript", "-e", "tell application \"System Events\" to set frontmost of (first process whose unix id is " + pid + ") to true");
            Thread.sleep(900);
            if (sh("osascript", "-e", ask).equals(pid)) return;
            if (unattended && tries < 3) continue; // focus can be lost for a moment
            String answer = progress.ask("The Forms window is not in front. Make it visible, then type ok to continue, or stop.");
            if (stop || answer.trim().equalsIgnoreCase("stop")) throw new IllegalStateException("stopped by the user");
        }
    }

    static BufferedImage shot(int n) throws Exception {
        front();
        BufferedImage image = robot.createScreenCapture(win);
        if (n > 0) ImageIO.write(image, "png", out.resolve("%03d.png".formatted(n)).toFile());
        return image;
    }

    /** Actions after which a popup, list of values, dialog or form should open or close. */
    static boolean opensOrClosesWindow(String action, String key, String target) {
        return switch (action) {
            case "fill", "pick", "menu", "doubleclick" -> true;
            case "key" -> key.replace(" ", "").matches("(?i)ctrl\\+(l|s|f11)|f4|enter|return|esc");
            case "click" -> target.matches("(?i).*\\b(ok|approve|find|save|cancel|yes|no)\\b.*");
            default -> false;
        };
    }

    /** Waits up to 5 s for the screen to differ from how it was before the action. */
    static void awaitChange(BufferedImage before) throws Exception {
        long since = System.currentTimeMillis();
        while (changed(before, shot(0)) < 20 && System.currentTimeMillis() - since < 5000) robot.delay(200);
        took("waiting for a popup", since);
    }

    /** How many of the sampled pixels differ. */
    static int changed(BufferedImage a, BufferedImage b) {
        int changed = 0;
        for (int y = 0; y < a.getHeight(); y += 4)
            for (int x = 0; x < a.getWidth(); x += 4)
                if (a.getRGB(x, y) != b.getRGB(x, y)) changed++;
        return changed;
    }

    /** Waits until the screen stops changing, so popups have time to appear. */
    static void settle() throws Exception {
        long since = System.currentTimeMillis();
        robot.delay(400);
        BufferedImage last = shot(0);
        // Still twice in a row, because Forms can pause before a popup appears.
        for (int i = 0, still = 0; i < 45 && still < 2; i++) {
            robot.delay(300);
            BufferedImage now = shot(0);
            still = changed(last, now) < 20 ? still + 1 : 0;
            last = now;
        }
        took("waiting for the screen to settle", since);
    }

    static boolean click(String target, int times, Progress ui) throws Exception {
        Point p = locate(target);
        if (p == null) { ui.log("   not found: " + target); return false; }
        front();
        robot.mouseMove(p.x, p.y);
        robot.delay(150);
        for (int i = 0; i < times; i++) {
            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
            robot.delay(60);
            robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
            robot.delay(90);
        }
        return true;
    }

    static boolean menu(String path, Progress ui) throws Exception {
        String where = "the menu bar";
        for (String item : path.split(">")) {
            if (!click("the menu item '" + item.trim() + "' in " + where, 1, ui)) return false;
            robot.delay(900);
            where = "the open '" + item.trim() + "' menu";
        }
        return true;
    }

    static void press(String combo) throws Exception {
        List<Integer> codes = new ArrayList<>();
        for (String part : combo.split("\\+")) {
            String p = part.trim().toUpperCase().replace(" ", "");
            codes.add(switch (p) {
                case "CTRL", "CONTROL" -> KeyEvent.VK_CONTROL;
                case "SHIFT" -> KeyEvent.VK_SHIFT;
                case "ALT" -> KeyEvent.VK_ALT;
                case "ESC", "ESCAPE" -> KeyEvent.VK_ESCAPE;
                case "RETURN", "ENTER" -> KeyEvent.VK_ENTER;
                case "PAGEDOWN" -> KeyEvent.VK_PAGE_DOWN;
                case "PAGEUP" -> KeyEvent.VK_PAGE_UP;
                default -> {
                    try { yield KeyEvent.class.getField("VK_" + p).getInt(null); }
                    catch (ReflectiveOperationException e) { throw new IllegalArgumentException("unknown key " + combo); }
                }
            });
        }
        front();
        codes.forEach(c -> { robot.keyPress(c); robot.delay(30); });
        codes.reversed().forEach(robot::keyRelease);
    }

    /** Types the text; when watching, stops as soon as another window becomes active. Returns the characters typed. */
    static int type(String text, boolean watch) throws Exception {
        String shifted = "~!@#$%^&*()_+{}|:\"<>?", base = "`1234567890-=[]\\;',./";
        front();
        Rectangle title = watch ? activeTitle(shot(0)) : null;
        int typed = 0;
        long since = System.currentTimeMillis();
        for (char c : text.toCharArray()) {
            int i = shifted.indexOf(c);
            boolean shift = i >= 0 || Character.isUpperCase(c);
            int code = KeyEvent.getExtendedKeyCodeForChar(i >= 0 ? base.charAt(i) : Character.toUpperCase(c));
            if (shift) robot.keyPress(KeyEvent.VK_SHIFT);
            robot.keyPress(code);
            robot.delay(30);
            robot.keyRelease(code);
            if (shift) robot.keyRelease(KeyEvent.VK_SHIFT);
            robot.delay(40);
            typed++;
            if (title != null) {
                // Time for Forms to close the popup and open the form.
                robot.delay(1200);
                if (!title.equals(activeTitle(shot(0)))) break;
            }
        }
        took("typing", since);
        return typed;
    }

    /** The top edge of the active window's blue title bar, or null. */
    static Rectangle activeTitle(BufferedImage image) {
        for (int y = 0; y < image.getHeight(); y++)
            for (int x = 0, run = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                boolean blue = (rgb >> 16 & 255) <= 25 && Math.abs((rgb >> 8 & 255) - 0x86) <= 20 && Math.abs((rgb & 255) - 0xcb) <= 20;
                if (blue) run++;
                if ((!blue || x == image.getWidth() - 1) && run >= 150) return new Rectangle(blue ? x - run + 1 : x - run, y, run, 1);
                if (!blue) run = 0;
            }
        return null;
    }

    // ---- progress window, beside the applet ----

    static final class Progress {
        final JFrame frame = new JFrame("Vision agent");
        final JTextArea planArea = new JTextArea(), logArea = new JTextArea();
        final JLabel status = new JLabel(" ");
        final JTextField input = new JTextField();
        final BlockingQueue<String> answers = new LinkedBlockingQueue<>();
        List<String> plan = List.of();
        String earlier = "", heading = ""; // a workflow keeps its finished steps on show
        boolean tucked; // no room beside Forms: minimized, and shown only to ask something

        Progress() throws Exception {
            SwingUtilities.invokeAndWait(() -> {
                Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
                for (JTextArea a : new JTextArea[] {planArea, logArea}) {
                    a.setEditable(false);
                    a.setLineWrap(true);
                    a.setWrapStyleWord(true);
                    a.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
                }
                JButton stopButton = new JButton("Stop");
                stopButton.addActionListener(e -> { stop = true; answers.offer("stop"); });
                JPanel bottom = new JPanel(new BorderLayout());
                bottom.add(input, BorderLayout.CENTER);
                bottom.add(stopButton, BorderLayout.EAST);
                input.setEnabled(false);
                input.addActionListener(e -> answers.offer(input.getText()));
                JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(planArea), new JScrollPane(logArea));
                split.setDividerLocation(220);
                frame.add(status, BorderLayout.NORTH);
                frame.add(split, BorderLayout.CENTER);
                frame.add(bottom, BorderLayout.SOUTH);
                int x = win.x + win.width + 6;
                frame.setBounds(x, win.y, Math.max(360, screen.width - x), win.height);
                frame.setAlwaysOnTop(true);
                frame.setAutoRequestFocus(false);
                frame.setVisible(true);
            });
        }

        /** Minimizes the window for good, so that it is not in the screenshots. Call on the Swing thread. */
        void tuckAway() {
            tucked = true;
            frame.setAlwaysOnTop(false); // opened from the Dock, it still goes behind Forms at the next step
            frame.setExtendedState(JFrame.ICONIFIED);
        }

        void status(String s) { SwingUtilities.invokeLater(() -> status.setText(" " + s)); }

        /** The next skill of a workflow starts in this same window. */
        void begin(String title) {
            if (!plan.isEmpty()) {
                StringBuilder b = new StringBuilder(heading);
                for (int i = 0; i < plan.size(); i++) b.append("[x] ").append(i + 1).append(". ").append(plan.get(i)).append('\n');
                earlier += b.append('\n');
            }
            plan = List.of();
            heading = title + "\n";
            String line = "=== Now working on " + title + " ===\n";
            SwingUtilities.invokeLater(() -> logArea.append(line));
        }

        void plan(List<String> steps) {
            plan = steps;
            steps.forEach(s -> System.out.println("PLAN " + s));
            step(0);
        }

        void step(int current) {
            StringBuilder b = new StringBuilder("Plan (made by " + model + ")\n").append(earlier).append(heading);
            for (int i = 0; i < plan.size(); i++)
                b.append(i + 1 == current ? "> " : i + 1 < current ? "[x] " : "[ ] ").append(i + 1).append(". ").append(plan.get(i)).append('\n');
            SwingUtilities.invokeLater(() -> {
                planArea.setText(b.toString());
                if (!earlier.isEmpty()) planArea.setCaretPosition(planArea.getDocument().getLength());
            });
        }

        void log(String line) {
            System.out.println(line);
            try {
                Files.writeString(out.resolve("run.log"), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                System.out.println("could not write the log: " + e.getMessage());
            }
            SwingUtilities.invokeLater(() -> {
                logArea.append(line + "\n");
                logArea.setCaretPosition(logArea.getDocument().getLength());
            });
        }

        /** Asks the person in this window and waits up to 10 minutes. */
        String ask(String question) throws Exception {
            if (unattended) {
                log("NOT ASKED (unattended): " + question);
                throw new IllegalStateException("unattended, so nobody can answer: " + question.lines().findFirst().orElse(""));
            }
            log("QUESTION: " + question);
            answers.clear();
            status("Waiting for your answer (type below, press Enter)");
            SwingUtilities.invokeLater(() -> {
                input.setEnabled(true);
                if (tucked) frame.setExtendedState(JFrame.NORMAL);
                frame.toFront();
            });
            // Bring this program in front of the applet, so the person can type at once.
            new ProcessBuilder("osascript", "-e", "tell application \"System Events\" to set frontmost of (first process whose unix id is "
                    + ProcessHandle.current().pid() + ") to true").inheritIO().start().waitFor();
            SwingUtilities.invokeLater(input::requestFocusInWindow);
            long since = System.currentTimeMillis();
            String answer = answers.poll(10, TimeUnit.MINUTES);
            took("waiting for your answer", since);
            SwingUtilities.invokeLater(() -> {
                input.setText("");
                input.setEnabled(false);
                if (tucked) frame.setExtendedState(JFrame.ICONIFIED);
            });
            if (answer == null) throw new IllegalStateException("no answer to: " + question);
            log("ANSWER: " + answer);
            return answer;
        }
    }
}
