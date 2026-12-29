import com.centroid.testautomation.core.forms.FormsSnapshot.Element;
import com.google.gson.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Screenshots of a hybrid run. Each value is pictured as it is entered, while its field is in view, so the check
 * before saving also covers fields that have since scrolled away. Every picture is kept in the run folder and named
 * in the log by a "SHOT run/file.png  what it shows" line, which the page turns into a link.
 */
class Shots {
    static final int PER_SHEET = 10; // the model loses small text on a taller sheet
    static int count;
    static BufferedImage last; // the field just entered, cut from its screenshot
    static String lastWindow; // and the window it is in
    static final Map<JsonObject, String> windows = new IdentityHashMap<>();
    static final Map<JsonObject, BufferedImage> fields = new IdentityHashMap<>(); // by the step that entered it
    static final Set<BufferedImage> whole = Collections.newSetFromMap(new IdentityHashMap<>()); // pictures that show all of the value

    static final List<JsonObject> pending = new ArrayList<>(); // entered values to read once the actions are over
    static Boolean ai; // asked once per run

    static void forget() {
        count = 0;
        last = null;
        ai = null;
        fields.clear();
        whole.clear();
        windows.clear();
        pending.clear();
    }

    /** Whether the model server answers. Without it a run goes on and does without the model's opinion. */
    static boolean aiOn() {
        if (ai == null && !VisionAgent.useAi) {
            ai = false;
            HybridAgent.ui.log("AI is turned off: vision checks are skipped");
        }
        if (ai == null) {
            try {
                var request = HttpRequest.newBuilder(URI.create(VisionAgent.ollama).resolve("/api/tags"))
                        .timeout(Duration.ofSeconds(3)).build();
                ai = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
                        .send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
            } catch (Exception e) {
                ai = false;
            }
            if (!ai) HybridAgent.ui.log("AI is off (the model server does not answer): vision checks are skipped");
        }
        return ai;
    }

    /** Sets the values aside for the summary. */
    static void later(List<JsonObject> entered) {
        pending.addAll(entered);
        entered.clear();
    }

    /** After the last action: the model reads the pictures and the result is only reported. */
    static void summary() {
        later(HybridAgent.entered);
        if (pending.isEmpty() || VisionAgent.stop || !aiOn()) return;
        try {
            HybridAgent.ui.status("Vision is reading the entered values for the summary");
            check(pending);
        } catch (Exception e) {
            HybridAgent.ui.log("[VISION SUMMARY] could not run: " + e.getMessage());
            HybridAgent.reviewAt = "after the last step";
            HybridAgent.reviewed("warn", "Entered values", System.currentTimeMillis(), "could not run: " + e.getMessage());
        }
        pending.clear();
    }

    /** Writes a picture to the run folder and names it in the log. A run never stops for want of a picture. */
    static void keep(BufferedImage image, String kind, String about) {
        if (kind != null && !automatic.contains(kind)) return;
        try {
            String file = "s%03d.png".formatted(++count);
            ImageIO.write(image, "png", VisionAgent.out.resolve(file).toFile());
            HybridAgent.ui.log("SHOT " + VisionAgent.out.getFileName() + "/" + file + "  " + about);
        } catch (Exception e) {
            HybridAgent.ui.log("   no screenshot: " + e.getMessage());
        }
    }

    /** The kinds of automatic picture; a skill's "Pictures" line takes fewer, or none. */
    static final List<String> KINDS = List.of("fields", "save", "create", "approve", "failure");
    static List<String> automatic = KINDS; // for the skill being run

    /** The screen, kept unless the skill left that kind out. A null kind is a picture the steps ask for: always kept. */
    static BufferedImage screen(String kind, String about) {
        BufferedImage image = VisionAgent.robot.createScreenCapture(VisionAgent.win);
        keep(image, kind, about);
        return image;
    }

    /** Call while the field has the cursor: that is when Forms is sure to show it. */
    static void field(Element e, String about) {
        BufferedImage image = screen("fields", about); // cut from it below even when not kept
        lastWindow = e.window();
        Rectangle box = new Rectangle(e.x() - 3, e.y() - 3, e.width() + 6, e.height() + 6);
        last = image.getRaster().getBounds().contains(e.x() + e.width() / 2, e.y() + e.height() / 2)
                ? copy(image.getSubimage(Math.max(box.x, 0), Math.max(box.y, 0),
                        Math.min(box.width, image.getWidth() - Math.max(box.x, 0)), Math.min(box.height, image.getHeight() - Math.max(box.y, 0))))
                : null;
    }

    static BufferedImage copy(BufferedImage part) {
        BufferedImage own = new BufferedImage(part.getWidth(), part.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = own.createGraphics();
        g.drawImage(part, 0, 0, null);
        g.dispose();
        return own;
    }

    private static final FontMetrics FORMS_TEXT = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
            .getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 14)); // measures as the Forms fields do

    /** Whether the box is too narrow to show all of this value. */
    static boolean truncated(Element field, String value) {
        return FORMS_TEXT.stringWidth(value) > field.width() - 6;
    }

    /** The cut-out fields one under another, each with its number, at twice the size. */
    static BufferedImage sheet(List<BufferedImage> parts, int first) {
        int width = 80 + 2 * parts.stream().mapToInt(BufferedImage::getWidth).max().orElse(1);
        int height = parts.stream().mapToInt(p -> 2 * p.getHeight() + 16).sum();
        BufferedImage sheet = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, width, height);
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 22));
        for (int i = 0, y = 0; i < parts.size(); i++) {
            BufferedImage p = parts.get(i);
            g.drawString((first + i) + ".", 12, y + p.getHeight() + 14);
            g.drawImage(p, 70, y + 8, 2 * p.getWidth(), 2 * p.getHeight(), null);
            y += 2 * p.getHeight() + 16;
            g.drawLine(0, y - 1, width, y - 1);
        }
        g.dispose();
        return sheet;
    }

    /**
     * Vision reads the sheets without being told what was entered, and the program compares. What was not read is
     * reported as such, never counted as agreeing.
     */
    static void check(List<JsonObject> entered) throws Exception {
        List<JsonObject> pictured = entered.stream().filter(fields::containsKey).toList();
        List<String> differs = new ArrayList<>(), unread = new ArrayList<>();
        entered.stream().filter(s -> !fields.containsKey(s)).forEach(s -> unread.add(name(s)));
        int same = 0;
        for (int from = 0; from < pictured.size(); from += PER_SHEET) {
            List<JsonObject> some = pictured.subList(from, Math.min(from + PER_SHEET, pictured.size()));
            BufferedImage sheet = sheet(some.stream().map(fields::get).toList(), 1);
            keep(sheet, "fields", "sheet of entered fields for the vision check");
            HybridAgent.modelReviews++;
            HybridAgent.reviewAt = "after the last step";
            long since = System.currentTimeMillis();
            int wrong = differs.size(), missed = unread.size(), agreed = same;
            JsonObject r = VisionAgent.json(VisionAgent.chat("You read text from pictures of Oracle Forms fields exactly. Do not guess.",
                    "The image shows " + some.size() + " numbered fields, one per row. Reply with ONLY JSON "
                            + "{\"seen\":[{\"n\":row number,\"text\":\"what the field shows, or empty when unreadable\"}]}.", sheet,
                    Schema.object("seen", Schema.list(Schema.object("n", Schema.number(), "text", Schema.text())))));
            Map<Integer, String> seen = new HashMap<>();
            if (r.has("seen") && r.get("seen").isJsonArray()) for (JsonElement e : r.getAsJsonArray("seen")) {
                JsonObject one = e.getAsJsonObject();
                if (one.has("n")) seen.put(one.get("n").getAsInt(), HybridAgent.str(one, "text").strip());
            }
            for (int i = 0; i < some.size(); i++) {
                String text = seen.getOrDefault(i + 1, ""), value = HybridAgent.str(some.get(i), "value");
                if (text.isEmpty()) unread.add(name(some.get(i)));
                // a part of the value is accepted only where the whole of it could not be pictured
                else if (HybridAgent.sameValue(value, text)
                        || !whole.contains(fields.get(some.get(i))) && HybridAgent.cutOff(value, text)) same++;
                else differs.add(name(some.get(i)) + ": entered " + value + ", screen reads " + text);
            }
            List<String> notes = new ArrayList<>(differs.subList(wrong, differs.size()));
            unread.subList(missed, unread.size()).forEach(u -> notes.add(u + ": could not be read"));
            HybridAgent.reviewed(notes.isEmpty() ? "ok" : "warn", "Entered values", since,
                    (same - agreed) + " of " + some.size() + " read on screen as entered" + (notes.isEmpty() ? ""
                            : "; " + String.join("; ", notes)));
        }
        HybridAgent.ui.log("[VISION SUMMARY] %d of %d entered values read on screen as entered".formatted(same, entered.size()));
        differs.forEach(d -> HybridAgent.ui.log("   differs: " + d));
        if (!unread.isEmpty()) HybridAgent.ui.log("   not checked by vision: " + String.join(", ", unread));
    }

    static String name(JsonObject step) {
        int line = HybridAgent.line(step);
        return HybridAgent.str(step, "field") + (line > 0 ? " on line " + line : "");
    }
}
