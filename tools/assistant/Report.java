import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;

/**
 * The audit report of a run: one HTML file with its screenshots inside, readable in any browser and printable to PDF.
 * It is made from what the run left in its folder. What a run did not record is shown as not recorded, never guessed.
 */
class Report {

    static final String RUN_BY = "Run by: ";
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** The line a run writes about who ran it, against what. */
    static String runBy(String user, String computer, String application, String account) {
        return RUN_BY + user + " | Computer: " + computer + " | Application: " + application + " | Account configured: " + account;
    }

    /** The report of one run, or of the runs of a workflow, in the order given. */
    static String html(List<Path> folders) throws IOException {
        StringBuilder body = new StringBuilder();
        List<String> results = new ArrayList<>();
        for (int i = 0; i < folders.size(); i++) results.add(run(body, folders.get(i), folders.size() > 1 ? "Step " + (i + 1) + ": " : ""));
        boolean all = results.stream().allMatch(r -> r.equals("completed"));
        return """
                <!doctype html><html lang="en"><meta charset="utf-8"><title>Audit report</title><style>
                body{font:14px/1.45 system-ui,sans-serif;max-width:1000px;margin:24px auto;padding:0 16px;color:#1a1d24}
                h1{font-size:22px;margin:0 0 4px}h2{font-size:17px;border-bottom:2px solid #ccd;padding-bottom:4px;margin-top:28px}h3{font-size:14px}
                table{border-collapse:collapse;width:100%%}th,td{border:1px solid #ccd;padding:5px 8px;text-align:left;vertical-align:top}th{background:#f1f2f7}
                .pass{color:#17662f;font-weight:600}.fail{color:#a11;font-weight:600}.muted{color:#667}
                img{max-width:100%%;border:1px solid #ccd;margin:6px 0}figure{margin:8px 0;break-inside:avoid}figcaption{color:#667}
                pre{white-space:pre-wrap;word-break:break-word;background:#f6f7fa;padding:10px;font-size:11px}tr{break-inside:avoid}
                </style><body><h1>Test run audit report</h1>
                <div class="muted">Made %s by %s from the files the run left. Overall: <span class="%s">%s</span></div>
                %s</body></html>
                """.formatted(LocalDateTime.now().format(WHEN), text(System.getProperty("user.name")), all ? "pass" : "fail",
                all ? "completed" : "not completed", body);
    }

    /** Adds one run to the page and says how it ended. */
    private static String run(StringBuilder to, Path folder, String title) throws IOException {
        Path log = folder.resolve("run.log");
        List<String> lines = Files.readAllLines(log);
        JsonObject summary = AgentGui.summary(log);
        String result = Assistant.str(summary, "result");
        to.append("<h2>").append(text(title + first(lines, "Task: ", "Run"))).append("</h2><table>");
        row(to, "Run", folder.getFileName().toString());
        row(to, "Started", started(folder.getFileName().toString()));
        String by = first(lines, RUN_BY, "");
        if (by.isEmpty()) row(to, "Run by", "not recorded (the run was made before this was kept)");
        else for (String part : (RUN_BY + by).split(" \\| ")) {
            int colon = part.indexOf(": ");
            row(to, part.substring(0, Math.max(colon, 0)), colon < 0 || part.length() == colon + 2 ? "not recorded" : part.substring(colon + 2));
        }
        row(to, "Request", first(lines, "Request: ", "not recorded"));
        to.append("<tr><th>Result</th><td class=\"").append(result.equals("completed") ? "pass" : "fail").append("\">")
                .append(text(result)).append("</td></tr>");
        if (summary.has("total")) row(to, "Time", Math.round(summary.get("total").getAsDouble()) + " s");
        JsonArray numbers = summary.getAsJsonArray("numbers");
        row(to, "Records", numbers.isEmpty() ? "none reported"
                : String.join("; ", numbers.asList().stream().map(JsonElement::getAsString).toList()));
        verdict(to, folder.resolve(Verified.VERDICT));
        to.append("</table>");

        // A step's screenshots are logged before its result line, so they wait for it.
        List<String> shots = new ArrayList<>(), problems = new ArrayList<>();
        StringBuilder steps = new StringBuilder();
        boolean repeated = false; // the steps are listed again near the end of the log, and screenshots can follow
        for (String line : lines) {
            if (line.startsWith("Who did each step")) repeated = true;
            Matcher m = AgentGui.STEP.matcher(line);
            if (line.startsWith("SHOT ")) shots.add(line.substring(5));
            else if (line.startsWith("FAILURE ") || line.startsWith("RUN FAILED") || line.startsWith("STOPPED")
                    || line.startsWith("Stopped") || line.startsWith("NOT DONE")) problems.add(line);
            else if (m.matches() && !repeated) {
                boolean ok = m.group(3).equals("ok");
                steps.append("<tr><td>").append(text(m.group(2))).append("</td><td class=\"").append(ok ? "pass\">passed" : "fail\">FAILED")
                        .append("</td><td>").append(text((m.group(4).replaceFirst("^, ", "") + (m.group(5) == null ? "" : " · " + m.group(5))).strip()))
                        .append("</td></tr>");
                if (!shots.isEmpty()) {
                    steps.append("<tr><td colspan=\"3\">");
                    shots.forEach(shot -> picture(steps, folder, shot));
                    steps.append("</td></tr>");
                    shots.clear();
                }
            }
        }
        if (!problems.isEmpty()) {
            to.append("<h3>What went wrong</h3><ul>");
            problems.forEach(p -> to.append("<li class=\"fail\">").append(text(p)).append("</li>"));
            to.append("</ul>");
        }
        to.append("<h3>Steps</h3>").append(steps.isEmpty() ? "<div class=\"muted\">No step was carried out.</div>"
                : "<table><tr><th>Step</th><th>Result</th><th>Time and how</th></tr>" + steps + "</table>");
        if (!shots.isEmpty()) {
            to.append("<h3>Other screenshots</h3>");
            shots.forEach(shot -> picture(to, folder, shot));
        }
        JsonArray reviews = summary.getAsJsonArray("reviewList");
        if (!reviews.isEmpty()) {
            to.append("<h3>Checks by the model</h3><ul>");
            reviews.forEach(r -> to.append("<li>").append(text(r.getAsString())).append("</li>"));
            to.append("</ul>");
        }
        to.append("<h3>Run log</h3><pre>").append(text(String.join("\n", lines))).append("</pre>");
        return result;
    }

    private static void verdict(StringBuilder to, Path file) throws IOException {
        if (!Files.exists(file)) {
            row(to, "Verdict of the tester", "none given");
            return;
        }
        JsonObject v = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        String said = Assistant.str(v, "ok").equals("true") ? "Worked (saved as \"" + Assistant.str(v, "name") + "\")"
                : "Did not work: " + Assistant.str(v, "wrong");
        String by = Assistant.str(v, "by");
        row(to, "Verdict of the tester", said + (by.isEmpty() ? "" : " · " + by + ", " + Assistant.str(v, "at")));
    }

    /** A screenshot named as in the log, "folder/s001.png  what it shows", put inside the page. */
    private static void picture(StringBuilder to, Path folder, String shot) {
        String[] parts = shot.split("  ", 2);
        String name = parts[0].substring(parts[0].lastIndexOf('/') + 1), label = parts.length > 1 ? parts[1] : name;
        to.append("<figure><figcaption>").append(text(label)).append("</figcaption>");
        try {
            if (!name.matches("s[0-9]+\\.png")) throw new IOException("not a screenshot");
            to.append("<img alt=\"").append(text(label)).append("\" src=\"data:image/png;base64,")
                    .append(Base64.getEncoder().encodeToString(Files.readAllBytes(folder.resolve(name)))).append("\">");
        } catch (IOException e) {
            to.append("<div class=\"fail\">The screenshot ").append(text(name)).append(" is missing.</div>");
        }
        to.append("</figure>");
    }

    private static String started(String folder) {
        try {
            return LocalDateTime.parse(folder.substring(folder.indexOf('-') + 1), DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")).format(WHEN);
        } catch (RuntimeException e) {
            return "not recorded";
        }
    }

    private static String first(List<String> lines, String start, String otherwise) {
        return lines.stream().filter(l -> l.startsWith(start)).map(l -> l.substring(start.length())).findFirst().orElse(otherwise);
    }

    private static void row(StringBuilder to, String name, String value) {
        to.append("<tr><th style=\"width:180px\">").append(text(name)).append("</th><td>").append(text(value)).append("</td></tr>");
    }

    static String text(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
