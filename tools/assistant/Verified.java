import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verified plans: saved samples the person has seen run and said worked. The sample holds the request and its values;
 * the plan is built from them and the skill by code, so the same values give the same steps. What is added here:
 * <ul>
 * <li>the navigation a run needed beyond its plan, put back into the plan next time;</li>
 * <li>a fingerprint of the skill, so that a changed skill is said to need checking again;</li>
 * <li>which values must be new each run, and the results to check.</li>
 * </ul>
 * A sample carries all this under "verified"; earlier verified states stay under "earlier".
 */
final class Verified {
    /** Written by the run beside its log: what it did beyond its plan. */
    static final String CORRECTED = "corrected.json";
    static final String VERDICT = "verdict.json";
    private static final Pattern RELATIVE = Pattern.compile("(?i)\\b(today|tomorrow|next|from now|in \\d+ (day|week|month)s?)\\b");
    private static final DateTimeFormatter FORMS_DATE = new DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("d-MMM-uuuu").toFormatter(Locale.ENGLISH);

    // ---- what a run did beyond its plan ----

    static String key(JsonObject step) {
        return Assistant.str(step, "op") + "|" + Fixes.subject(step).toLowerCase() + "|" + Assistant.str(step, "line");
    }

    /**
     * done: the steps that succeeded, in order. own: the plan's own steps, as the same objects. Returns
     * {"corrections": [{"before": key, "steps": [...]}], "cannot": [text]}: only navigation can be repeated.
     */
    static JsonObject beyond(List<JsonObject> own, List<JsonObject> done) {
        Set<JsonObject> planned = Collections.newSetFromMap(new IdentityHashMap<>());
        planned.addAll(own);
        Set<String> keys = new HashSet<>();
        own.forEach(s -> keys.add(key(s)));
        JsonArray corrections = new JsonArray(), cannot = new JsonArray(), waiting = new JsonArray();
        Set<JsonObject> ran = Collections.newSetFromMap(new IdentityHashMap<>());
        int reached = -1;
        for (JsonObject step : done) {
            if (planned.contains(step)) {
                ran.add(step);
                for (int i = 0; i < own.size(); i++) if (own.get(i) == step) reached = Math.max(reached, i);
                if (!waiting.isEmpty()) {
                    JsonObject c = new JsonObject();
                    c.addProperty("before", key(step));
                    c.add("steps", waiting.deepCopy());
                    corrections.add(c);
                    while (!waiting.isEmpty()) waiting.remove(0);
                }
            } else if (Review.navigation(step)) {
                JsonObject kept = step.deepCopy();
                kept.remove("kept");
                waiting.add(kept);
            } else if (!keys.contains(key(step)) && !Assistant.str(step, "op").matches("wait|read|expect|picture")) {
                cannot.add(HybridAgent.describe(step));
            }
        }
        for (int i = 0; i < reached; i++)
            if (!ran.contains(own.get(i))) cannot.add("left out: " + HybridAgent.describe(own.get(i)));
        JsonObject out = new JsonObject();
        out.add("corrections", corrections);
        out.add("cannot", cannot);
        return out;
    }

    /** Puts kept corrections into a plan's steps, before the step each one was needed for. Returns how many steps. */
    static int insert(JsonArray steps, JsonArray corrections) {
        List<JsonElement> out = new ArrayList<>();
        Set<JsonElement> used = Collections.newSetFromMap(new IdentityHashMap<>());
        int added = 0;
        for (JsonElement s : steps) {
            for (JsonElement c : corrections) {
                JsonObject correction = c.getAsJsonObject();
                if (used.contains(c) || !Assistant.str(correction, "before").equals(key(s.getAsJsonObject()))) continue;
                used.add(c);
                for (JsonElement extra : correction.getAsJsonArray("steps")) {
                    JsonObject kept = extra.getAsJsonObject().deepCopy();
                    kept.addProperty("kept", "true");
                    out.add(kept);
                    added++;
                }
            }
            out.add(s);
        }
        while (!steps.isEmpty()) steps.remove(0);
        out.forEach(steps::add);
        return added;
    }

    // ---- which verified plan a request is ----

    static String words(String text) {
        return text.toLowerCase().replaceAll("\\s+", " ").replaceAll("[ .!]+$", "").strip();
    }

    /** Which values are given, not what they are: the same names on the same lines are the same use case. */
    static Set<String> shape(JsonObject values) {
        Set<String> names = new TreeSet<>();
        shape(values, "", names);
        return names;
    }

    private static void shape(JsonObject values, String where, Set<String> names) {
        if (values.has("parts")) {
            JsonArray parts = values.getAsJsonArray("parts");
            for (int i = 0; i < parts.size(); i++) shape(parts.get(i).getAsJsonObject(), "step " + (i + 1) + " ", names);
            return;
        }
        if (values.has("header")) given(values.getAsJsonObject("header"), where, names);
        if (values.has("lines")) {
            JsonArray lines = values.getAsJsonArray("lines");
            for (int i = 0; i < lines.size(); i++) given(lines.get(i).getAsJsonObject(), where + "line " + (i + 1) + " ", names);
        }
    }

    private static void given(JsonObject block, String where, Set<String> names) {
        for (String key : block.keySet()) if (!Assistant.str(block, key).isBlank()) names.add(where + key);
    }

    /** kind: "same" values, "values" differ only, or "similar": the same skill with other values given. */
    record Match(JsonObject sample, String kind, List<String> differs, boolean stale) {}

    static Match match(JsonArray samples, String form, JsonObject values, String fingerprint) {
        Match best = null;
        int bestRank = 0;
        for (JsonElement e : samples) {
            JsonObject s = e.getAsJsonObject();
            if (!s.has("verified") || !s.has("values") || !Ids.local(Assistant.str(s, "form")).equals(form)) continue;
            JsonObject saved = s.getAsJsonObject("values").deepCopy(), asked = values.deepCopy();
            saved.remove("expect");
            asked.remove("expect");
            // A value made new for a run is the same value.
            if (s.getAsJsonObject("verified").has("fresh")) for (JsonElement f : s.getAsJsonObject("verified").getAsJsonArray("fresh"))
                for (JsonObject v : new JsonObject[] {saved, asked}) {
                    JsonObject block = block(v, f.getAsString());
                    String key = field(f.getAsString());
                    if (block != null && block.has(key)) block.addProperty(key, Assistant.str(block, key).replaceFirst(STAMP, ""));
                }
            Set<String> a = shape(saved), b = shape(asked), differs = new TreeSet<>(a);
            differs.addAll(b);
            differs.removeIf(n -> a.contains(n) && b.contains(n));
            String kind = saved.equals(asked) ? "same" : differs.isEmpty() ? "values" : "similar";
            boolean stale = !Assistant.str(s.getAsJsonObject("verified"), "skill").equals(fingerprint);
            int rank = (kind.equals("same") ? 6 : kind.equals("values") ? 4 : 2) + (stale ? 0 : 1);
            if (rank > bestRank) {
                best = new Match(s, kind, List.copyOf(differs), stale);
                bestRank = rank;
            }
        }
        return best;
    }

    /** What the page says about the match. */
    static String said(Match m, String mode, int added) {
        JsonObject v = m.sample().getAsJsonObject("verified");
        String name = "\"" + Assistant.str(m.sample(), "name") + "\" (verified " + Assistant.str(v, "at") + ", "
                + modeName(Assistant.str(v, "mode")) + ")";
        if (m.stale()) return "Needs re-check: the skill has changed since " + name + ". Planned from the skill as it is now.";
        if (m.kind().equals("similar")) return "Similar to " + name + " but not the same: " + String.join(", ", m.differs())
                + " is given in only one of them. Planned fresh.";
        return (m.kind().equals("same") ? "Verified plan: " : "Same use case as a verified plan, with other values: ") + name
                + (added > 0 ? ". " + added + " step(s) it needed are included." : ".")
                + (mode.equals(Assistant.str(v, "mode")) ? "" : " Not yet verified for " + modeName(mode) + ".");
    }

    static String modeName(String mode) {
        return switch (mode) {
            case "fill" -> "fill, do not save";
            case "save" -> "fill and save";
            case "approve" -> "fill, save and approve";
            default -> "check only";
        };
    }

    /** The skill's own files, and for a workflow those of its skills. */
    static String fingerprint(String id) throws IOException {
        StringBuilder all = new StringBuilder(Versions.now(id).toString());
        Path file = Store.definition(id);
        if (Files.exists(file)) {
            JsonObject definition = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            if (definition.has("parts")) for (JsonElement p : definition.getAsJsonArray("parts"))
                all.append(Versions.now(Ids.local(Assistant.str(p.getAsJsonObject(), "skill"))));
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(all.toString().getBytes(StandardCharsets.UTF_8)), 0, 8);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- values that change from one day or run to the next ----

    /** A date is kept as today+N when the request spoke of it relative to the day. */
    static String relative(String value, String text, LocalDate ran) {
        if (!RELATIVE.matcher(text).find()) return value;
        try {
            long days = ChronoUnit.DAYS.between(ran, LocalDate.parse(value.strip(), FORMS_DATE));
            // A date of the day itself is "today" only when the request says so: "tomorrow" saved yesterday is not.
            return days > 0 ? "today+" + days : days == 0 && text.toLowerCase().contains("today") ? "today" : value;
        } catch (java.time.format.DateTimeParseException e) {
            return value;
        }
    }

    static boolean past(String value, LocalDate today) {
        try {
            return LocalDate.parse(value.strip(), FORMS_DATE).isBefore(today);
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
    }

    /** A value that must be new gets the time of this run after it, in place of an earlier one. */
    static final String STAMP = " #\\d{6}-\\d{6}$";

    static String renewed(String value, LocalDateTime now) {
        return value.replaceFirst(STAMP, "") + " #" + now.format(DateTimeFormatter.ofPattern("yyMMdd-HHmmss"));
    }

    /** The block of the values that "header.name" or "line2.name" points into; null when there is none. */
    static JsonObject block(JsonObject values, String name) {
        Matcher m = Pattern.compile("(header|line(\\d+))\\..+").matcher(name);
        if (!m.matches()) return null;
        if (m.group(2) == null) return values.has("header") ? values.getAsJsonObject("header") : null;
        int line = Integer.parseInt(m.group(2)) - 1;
        return values.has("lines") && line < values.getAsJsonArray("lines").size()
                ? values.getAsJsonArray("lines").get(line).getAsJsonObject() : null;
    }

    static String field(String name) {
        return name.substring(name.indexOf('.') + 1);
    }

    static String host(String url) {
        try {
            String host = URI.create(url.strip()).getHost();
            return host == null ? "" : host;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /**
     * A sample saved over one that was verified: it stays verified only when the request and values are the same;
     * what was verified before is kept under "earlier" either way.
     */
    static void carry(JsonObject old, JsonObject sample) {
        if (old == null) return;
        JsonArray earlier = old.has("earlier") ? old.getAsJsonArray("earlier").deepCopy() : new JsonArray();
        boolean unchanged = old.has("verified") && !sample.has("verified")
                && Objects.equals(old.get("values"), sample.get("values")) && Objects.equals(old.get("text"), sample.get("text"))
                && Objects.equals(old.get("form"), sample.get("form"));
        if (unchanged) sample.add("verified", old.get("verified"));
        else if (old.has("verified")) {
            JsonObject before = old.deepCopy();
            before.remove("earlier");
            earlier.add(before);
        }
        if (!earlier.isEmpty()) sample.add("earlier", earlier);
    }
}
