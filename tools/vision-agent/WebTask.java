import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.pages.web.GenericWebPage;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;
import com.google.gson.*;
import com.microsoft.playwright.Page;
import java.nio.file.*;
import java.util.*;
import java.util.List;

/**
 * A task on the OAF web pages, done with the framework's own Playwright pages: sign in, open the menu function, then
 * the steps of the plan by the visible names of links and fields. It only looks things up: a step that would change
 * data is refused. No model is used unless a click or an entry fails; then the model suggests which name on the
 * page was meant.
 *
 * <p>Run from the project root after "mvn compile":
 * java -cp "target/classes:src/test/resources:target/lib/*" tools/vision-agent/WebTask.java plan.json
 * The plan is {"responsibility", "menu", "steps": [{"op": "select|enter|choose|expect|open-result|report", ...}]}.
 */
public class WebTask {
    static final String CHANGES = "(?i)(save|submit|apply|delete|remove|update|create|approve|reject|terminate)\\b.*";

    /** What the page shows: "label: value" pairs, and the rows of its tables as "heading=value | ...". */
    static final String READ = """
            () => {
              const text = e => (e.innerText || '').replace(/\\s+/g, ' ').trim();
              const seen = e => e.offsetParent !== null;
              const out = [];
              for (const table of document.querySelectorAll('table')) {
                const rows = [...table.rows];
                const at = rows.findIndex(r => r.cells.length > 2 && [...r.cells].every(c => c.tagName === 'TH'));
                if (at < 0 || !seen(table)) continue;
                const heads = [...rows[at].cells].map(text);
                for (const r of rows.slice(at + 1, at + 26)) {
                  if (r.cells.length !== heads.length || r.querySelector('table')) continue;
                  const row = [...r.cells].map((c, i) => heads[i] && text(c) ? heads[i] + '=' + text(c) : '').filter(Boolean);
                  if (row.length > 1) out.push('ROW ' + row.join(' | '));
                }
              }
              for (const cell of document.querySelectorAll('td, th')) {
                if (cell.querySelector('table, input, select') || !seen(cell)) continue;
                const label = text(cell);
                const prompt = cell.querySelector('label, [class*=Prompt], [class*=prompt]') || /:$/.test(label);
                if (!prompt || !label || label.length > 40) continue;
                let next = cell.nextElementSibling;
                while (next && !text(next)) next = next.nextElementSibling;
                if (next && text(next).length < 200) out.push('PAIR ' + label.replace(/\\s*:$/, '') + ': ' + text(next));
              }
              return [...new Set(out)];
            }""";

    static OafLoginPage web;
    static GenericWebPage page;

    /** A name the model suggests may not hold any of these anywhere: stricter than for the skill's own steps. */
    static final String RISKY = "(?i).*\\b(save|submit|apply|delete|remove|update|create|approve|reject|terminate|cancel|add|new|purge|close|complete|checkout|order)\\b.*";

    /** The names a step could mean: what can be clicked, or the labels of what can be filled in. */
    static final String NAMES = """
            fields => {
              const text = e => (e.innerText || e.value || e.title || e.alt || e.getAttribute('aria-label') || '').replace(/\\s+/g, ' ').trim();
              const found = fields
                ? [...document.querySelectorAll('input:not([type=hidden]), select, textarea')].filter(e => e.offsetParent !== null)
                    .map(e => ((e.labels && e.labels[0] && e.labels[0].innerText) || e.title || e.getAttribute('aria-label') || '').replace(/\\s+/g, ' ').trim())
                : [...document.querySelectorAll('a, button, input[type=button], input[type=submit], img[alt], [role=button], [role=tab]')]
                    .filter(e => e.offsetParent !== null).map(text);
              return [...new Set(found.filter(t => t && t.length < 60))].slice(0, 150);
            }""";

    public static void main(String[] args) {
        for (int i = 0; i + 1 < args.length; i++) if (args[i].equals("--model")) VisionAgent.model = args[i + 1];
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, java.nio.charset.StandardCharsets.UTF_8));
        OpenForms.configure();
        OpenForms.stopOnRequest();
        long begun = System.currentTimeMillis();
        try {
            JsonObject plan = JsonParser.parseString(Files.readString(Path.of(args[args.length - 1]))).getAsJsonObject();
            JsonArray steps = plan.getAsJsonArray("steps");
            steps.forEach(s -> System.out.println("PLAN " + describe(s.getAsJsonObject())));
            web = OpenForms.signIn(text(plan, "responsibility"));
            page = new GenericWebPage();
            web.openOafFunction(text(plan, "menu"));
            int n = 0;
            for (JsonElement e : steps) {
                JsonObject step = e.getAsJsonObject();
                long since = System.currentTimeMillis();
                String who = "[AGENT] ";
                try {
                    try {
                        perform(step);
                    } catch (Exception x) {
                        JsonObject other = instead(step, x);
                        if (other == null) throw x;
                        who = "[AGENT + VISION] ";
                        step = other;
                        perform(step);
                    }
                } catch (Exception x) {
                    System.out.println(who + ++n + ". " + describe(step) + "   FAILED: " + first(x));
                    report(); // what the page showed instead
                    throw x;
                }
                System.out.println(who + ++n + ". " + describe(step) + "   ok, %.1f s".formatted((System.currentTimeMillis() - since) / 1000.0));
            }
            System.out.println("All steps done.");
            System.out.println("Time: %.0f s in total".formatted((System.currentTimeMillis() - begun) / 1000.0));
            System.exit(0);
        } catch (Exception e) {
            System.out.println("STOPPED: " + first(e));
            System.exit(1);
        }
    }

    static void perform(JsonObject step) throws Exception {
        String op = text(step, "op"), target = text(step, "target"), value = text(step, "value");
        switch (op) {
            case "select" -> {
                if (target.matches(CHANGES)) throw new IllegalStateException("'" + target + "' would change data; web tasks only look things up");
                page.select(target);
            }
            case "enter" -> page.enter(text(step, "field"), value);
            case "choose" -> page.choose(text(step, "field"), value);
            case "expect" -> DriverManager.getPage().getByText(target).first().waitFor();
            case "open-result" -> openResult(value);
            case "report" -> {
                if (report() == 0) throw new IllegalStateException("the page shows no values to read");
                return;
            }
            default -> throw new IllegalStateException("unknown step " + op);
        }
        settle();
    }

    /** The failed click or entry with another name from the page, or null. The value is never changed. */
    @SuppressWarnings("unchecked")
    static JsonObject instead(JsonObject step, Exception problem) {
        String op = text(step, "op"), key = op.equals("select") ? "target" : "field";
        if (!op.matches("select|enter|choose") || text(step, key).matches(CHANGES)) return null;
        try {
            System.out.println("Step failed: " + first(problem) + ". The model is looking at the page");
            List<String> names = (List<String>) DriverManager.getPage().evaluate(NAMES, !op.equals("select"));
            var shot = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(DriverManager.getPage().screenshot()));
            String name = suggest(shot, describe(step), names);
            if (name == null) return null;
            System.out.println("Vision suggests '" + name + "' instead of '" + text(step, key) + "'");
            JsonObject other = step.deepCopy();
            other.addProperty(key, name);
            return other;
        } catch (Exception e) {
            System.out.println("The model could not help: " + first(e));
            return null;
        }
    }

    /** One of the names, chosen by the model; null when none fits or the choice could change data. */
    static String suggest(java.awt.image.BufferedImage page, String step, List<String> names) throws Exception {
        JsonObject r = VisionAgent.json(VisionAgent.chat("You help a program that only looks things up on an Oracle web page.",
                "This step failed because the page has no such name: " + step + "\nNames on the page: " + new Gson().toJson(names)
                        + "\nWhich one of these names means the same thing? Reply with ONLY JSON {\"name\":\"exactly one of the names, or empty when none does\"}.",
                page, true));
        String name = VisionAgent.str(r, "name");
        return names.contains(name) && !name.matches(RISKY) ? name : null;
    }

    /** The link in the results row that holds the value: the value itself when it is the link, else the row's first. */
    static void openResult(String value) {
        Page now = DriverManager.getPage();
        var link = now.getByRole(com.microsoft.playwright.options.AriaRole.LINK, new Page.GetByRoleOptions().setName(value).setExact(true));
        if (link.count() > 0) {
            link.first().click();
            return;
        }
        var rows = now.locator("tr:not(:has(tr)):has(a)").filter(new com.microsoft.playwright.Locator.FilterOptions().setHasText(value));
        if (rows.count() == 0) throw new IllegalStateException("no result shows " + value);
        if (rows.count() > 1) {
            report();
            throw new IllegalStateException(rows.count() + " results show " + value + ". Give the instance number to pick one.");
        }
        rows.first().locator("a:visible").first().click();
    }

    static void settle() {
        Page now = DriverManager.getPage();
        now.waitForTimeout(500);
        now.waitForLoadState();
        now.waitForTimeout(1000); // OAF redraws parts of a page after it has loaded
    }

    @SuppressWarnings("unchecked")
    static int report() {
        List<String> found = (List<String>) DriverManager.getPage().evaluate(READ);
        System.out.println("RESULT PAGE " + DriverManager.getPage().title());
        found.forEach(line -> System.out.println("RESULT " + line));
        return found.size();
    }

    static String describe(JsonObject s) {
        return switch (text(s, "op")) {
            case "enter", "choose" -> text(s, "field") + " = \"" + text(s, "value") + "\"";
            case "select" -> "Click " + text(s, "target");
            case "expect" -> "Wait for " + text(s, "target");
            case "open-result" -> "Open the result for " + text(s, "value");
            case "report" -> "Read the page";
            default -> text(s, "op");
        };
    }

    /** The message on one line; a Playwright error says what happened a few lines down. */
    static String first(Exception e) {
        String all = String.valueOf(e.getMessage()).replaceAll("\\s+", " ").trim();
        return all.length() > 300 ? all.substring(0, 300) : all;
    }

    static String text(JsonObject o, String key) {
        return o.has(key) ? o.get(key).getAsString() : "";
    }
}
