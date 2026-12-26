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
    static String model = "gemma4:26b-mlx", ollama = "http://localhost:11434/api/chat", pid;
    static Rectangle win = new Rectangle(0, 28, 1025, 876);
    static Robot robot;
    static Path out;
    static volatile boolean stop;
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
        String goal = Files.readString(task), skills = Files.readString(home.resolve("skills/forms.md"));
        out = Path.of("target/vision-agent", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(out);
        robot = new Robot();
        Progress ui = new Progress();
        try {
            run(goal, skills, ui, dry);
        } catch (Exception e) {
            ui.log("STOPPED: " + e.getMessage());
        }
        ui.status("Finished. Log: " + out);
        if (!dry) Thread.sleep(20_000);
        System.exit(0);
    }

    static void run(String goal, String skills, Progress ui, boolean dry) throws Exception {
        ui.status("Planning with " + model);
        JsonObject planned = json(chat("You turn a user's instruction into a short numbered plan for an Oracle Forms window. Follow the skill.\n\n" + skills,
                "Instruction:\n" + goal + "\nReply with ONLY JSON {\"steps\":[\"...\"]}.", null, true));
        List<String> plan = new ArrayList<>();
        planned.getAsJsonArray("steps").forEach(s -> plan.add(s.getAsString()));
        ui.plan(plan);

        String system = "You operate an Oracle Forms window using only the screenshot. Follow the skill.\n\n" + skills + """

                Reply with ONLY one JSON object, the single next action:
                {"step":<plan step number>,"why":"short","action":"key|type|click|doubleclick|menu|read|ask|done",
                 "key":"e.g. Tab or Ctrl+S","target":"the field, button or row, described so it can be found","text":"text to type, menu path like File>Switch Responsibility, or question","header":true|false,"expect":"what the screen should show afterwards"}
                header is true when a type action goes into a field in the header of a form (above the lines); the program clicks that field first.
                After typing into a form field the program presses Tab itself, so do not press Tab again to leave that field. It does not do this in a list of values or its Find box.
                type enters text where the cursor is now; target names the field you believe has the cursor. read returns the value of target.
                done only when every step of the plan is complete and visible on screen.""";
        List<String> history = new ArrayList<>(), recent = new ArrayList<>();
        boolean approved = false;
        for (int n = 1; n <= MAX_ACTIONS && !stop; n++) {
            ui.status("Action " + n + ": thinking");
            StringBuilder user = new StringBuilder("Instruction:\n" + goal + "\nPlan:\n");
            for (int i = 0; i < plan.size(); i++) user.append(i + 1).append(". ").append(plan.get(i)).append('\n');
            user.append("\nWhat happened so far (oldest first):\n");
            history.subList(Math.max(0, history.size() - 25), history.size()).forEach(h -> user.append("- ").append(h).append('\n'));
            user.append("\nThe screenshot is the screen now. What is the next action?");
            JsonObject a = json(chat(system, user.toString(), shot(n), true));
            String action = str(a, "action"), key = str(a, "key"), target = str(a, "target"), text = str(a, "text");
            String did = switch (action) {
                case "key" -> "key " + key;
                case "type" -> "type \"" + text + "\" in " + target;
                case "menu" -> "menu " + text;
                default -> action + " " + (target.isEmpty() ? text : target);
            };
            ui.step(a.has("step") ? a.get("step").getAsInt() : 0);
            ui.log(n + ". " + did + "   (" + str(a, "why") + ")");
            if (dry) return;

            recent.add(did);
            if (recent.size() > 6) recent.removeFirst();
            if (!key.equalsIgnoreCase("Tab") && Collections.frequency(recent, did) >= 3) {
                action = "ask";
                text = "I have tried \"" + did + "\" three times. What should I do?";
            }
            if (action.equals("done")) { ui.log("The model reports the task is complete."); return; }
            if (action.equals("ask")) {
                String answer = ui.ask(text);
                history.add("asked the user: " + text + " -> user said: " + answer);
                recent.clear();
                continue;
            }
            if (action.equals("read")) {
                String value = str(json(chat("Read values from the screenshot exactly. Do not guess.",
                        "What is the value of " + target + "? Reply ONLY JSON {\"value\":\"...\"}, empty if blank.", shot(n), true)), "value");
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
            boolean sent = switch (action) {
                case "key" -> { press(key); yield true; }
                case "type" -> {
                    // A form that has just opened may not have the keyboard, and the cursor may be in another header field.
                    if (headerField(a, target)) {
                        if (!click(headerBox(target), 1, ui)) yield false;
                        settle();
                    }
                    type(text);
                    // Leaving the field makes Forms validate it; a list of values must keep the cursor in Find.
                    if (!target.toLowerCase().matches(".*(\\bfind\\b|list of values|\\blov\\b|search).*")) {
                        robot.delay(300);
                        press("Tab");
                        did += ", then Tab";
                        ui.log("   pressed Tab");
                    }
                    yield true;
                }
                case "click" -> click(target, 1, ui);
                case "doubleclick" -> click(target, 2, ui);
                case "menu" -> menu(text, ui);
                default -> false;
            };
            if (!sent) { history.add(did + " -> NOT DONE: target not found or unknown action"); continue; }
            approved |= approveClick;
            settle();
            String expect = str(a, "expect");
            JsonObject c = json(chat("You check the result of one action in an Oracle Forms window. Report only what is visible. "
                            + "Look for popup windows, dialogs, list of values windows, and error or FRM-/APP- messages, including the status bar at the bottom.",
                    "Action performed: " + did + "\nExpected: " + expect + "\nReply ONLY JSON {\"ok\":true|false,\"popup\":\"title or empty\",\"error\":\"message or empty\",\"observed\":\"one sentence\"}.",
                    shot(n), true));
            String popup = str(c, "popup"), error = str(c, "error");
            boolean ok = c.has("ok") && c.get("ok").getAsBoolean();
            String seen = (ok ? "OK. " : "NOT AS EXPECTED. ") + str(c, "observed") + (popup.isEmpty() ? "" : " Popup: " + popup) + (error.isEmpty() ? "" : " ERROR: " + error);
            ui.log("   " + seen);
            history.add(did + " -> " + seen);
        }
        ui.log(stop ? "Stopped by the user." : "Stopped: reached " + MAX_ACTIONS + " actions.");
    }

    static boolean headerField(JsonObject action, String target) {
        String t = target.toLowerCase();
        if (t.matches(".*\\b(lines?|column)\\b.*") && !t.contains("header")) return false;
        return str(action, "header").equals("true") || t.contains("header") || t.contains("description");
    }

    static String headerBox(String target) {
        if (target.toLowerCase().contains("description")) return "the text box to the right of the label 'Description' in the top header "
                + "of the form window, below Number (not the Description column of the lines)";
        return "the text box of this field in the top header of the form window, not a column of the lines: " + target;
    }

    // ---- model ----

    static String chat(String system, String user, BufferedImage image, boolean asJson) throws Exception {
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
        options.addProperty("num_ctx", 16384);
        options.addProperty("num_predict", 1200);
        body.addProperty("model", model);
        body.addProperty("stream", false);
        body.addProperty("think", false);
        if (asJson) body.addProperty("format", "json");
        body.add("options", options);
        body.add("messages", messages);
        var request = HttpRequest.newBuilder(URI.create(ollama)).timeout(java.time.Duration.ofMinutes(3))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("Ollama " + response.statusCode() + ": " + response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject("message").get("content").getAsString();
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

    static void front() throws Exception {
        String ask = "tell application \"System Events\" to unix id of first process whose frontmost is true";
        if (sh("osascript", "-e", ask).equals(pid)) return;
        sh("osascript", "-e", "tell application \"System Events\" to set frontmost of (first process whose unix id is " + pid + ") to true");
        Thread.sleep(900);
        if (!sh("osascript", "-e", ask).equals(pid)) throw new IllegalStateException("the Forms window is not in front");
    }

    static BufferedImage shot(int n) throws Exception {
        front();
        BufferedImage image = robot.createScreenCapture(win);
        if (n > 0) ImageIO.write(image, "png", out.resolve("%03d.png".formatted(n)).toFile());
        return image;
    }

    /** Waits until the screen stops changing, so popups have time to appear. */
    static void settle() throws Exception {
        robot.delay(1500);
        BufferedImage last = shot(0);
        for (int i = 0; i < 20; i++) {
            robot.delay(700);
            BufferedImage now = shot(0);
            int changed = 0;
            for (int y = 0; y < now.getHeight(); y += 4)
                for (int x = 0; x < now.getWidth(); x += 4)
                    if (now.getRGB(x, y) != last.getRGB(x, y)) changed++;
            if (changed < 20) return;
            last = now;
        }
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

    static void type(String text) throws Exception {
        String shifted = "~!@#$%^&*()_+{}|:\"<>?", base = "`1234567890-=[]\\;',./";
        front();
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
        }
    }

    // ---- progress window, beside the applet ----

    static final class Progress {
        final JFrame frame = new JFrame("Vision agent");
        final JTextArea planArea = new JTextArea(), logArea = new JTextArea();
        final JLabel status = new JLabel(" ");
        final JTextField input = new JTextField();
        final BlockingQueue<String> answers = new LinkedBlockingQueue<>();
        List<String> plan = List.of();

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

        void status(String s) { SwingUtilities.invokeLater(() -> status.setText(" " + s)); }

        void plan(List<String> steps) {
            plan = steps;
            steps.forEach(s -> System.out.println("PLAN " + s));
            step(0);
        }

        void step(int current) {
            StringBuilder b = new StringBuilder("Plan (made by " + model + ")\n");
            for (int i = 0; i < plan.size(); i++)
                b.append(i + 1 == current ? "> " : i + 1 < current ? "[x] " : "[ ] ").append(i + 1).append(". ").append(plan.get(i)).append('\n');
            SwingUtilities.invokeLater(() -> planArea.setText(b.toString()));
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
            log("QUESTION: " + question);
            answers.clear();
            status("Waiting for your answer (type below, press Enter)");
            SwingUtilities.invokeLater(() -> {
                input.setEnabled(true);
                frame.toFront();
            });
            // Bring this program in front of the applet, so the person can type at once.
            new ProcessBuilder("osascript", "-e", "tell application \"System Events\" to set frontmost of (first process whose unix id is "
                    + ProcessHandle.current().pid() + ") to true").inheritIO().start().waitFor();
            SwingUtilities.invokeLater(input::requestFocusInWindow);
            String answer = answers.poll(10, TimeUnit.MINUTES);
            SwingUtilities.invokeLater(() -> {
                input.setText("");
                input.setEnabled(false);
            });
            if (answer == null) throw new IllegalStateException("no answer to: " + question);
            log("ANSWER: " + answer);
            return answer;
        }
    }
}
