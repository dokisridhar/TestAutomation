package com.centroid.testautomation.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Values read from the application during a scenario, for example the requisition number Oracle assigns on Save.
 *
 * <p>A capture step stores the value under a name. The report lists every captured value, and later steps can use it
 * by writing {@code {name}} in a text they type (see {@link #resolve}). Per thread, like {@link ScenarioContext}.
 */
public final class CapturedValues {

    private static final Logger LOG = LoggerFactory.getLogger(CapturedValues.class);
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_.-]*(?:\\[[A-Za-z0-9]+])?)}");

    /** One captured value. {@code source} is {@code OAF} or {@code FORMS}. */
    public record Captured(String name, String label, String value, String source, String where) {
    }

    /** This scenario's captures (what the report shows for the scenario). Cleared after each scenario. */
    private static final ThreadLocal<Map<String, Captured>> CURRENT = ThreadLocal.withInitial(LinkedHashMap::new);
    /** Every value captured so far in this run, in order, per name. Survives scenarios so a later scenario can use them. */
    private static final Map<String, Map<String, List<String>>> RUN = new java.util.concurrent.ConcurrentHashMap<>();
    /** Which group of scenarios share values. See {@link #scopeFor}. */
    private static final ThreadLocal<String> SCOPE = ThreadLocal.withInitial(() -> "run");
    private static final Object FILE_LOCK = new Object();
    private static final java.nio.file.Path FILE =
            java.nio.file.Path.of(System.getProperty("ta.run.dir", "target/run"), "captured-values.tsv");

    static {
        // A fresh run starts empty; a rerun (capture.reuse=true) picks up what the earlier attempt captured.
        if ("true".equalsIgnoreCase(System.getProperty("capture.reuse", "false"))) {
            load();
        } else {
            try {
                java.nio.file.Files.deleteIfExists(FILE);
            } catch (java.io.IOException e) {
                LOG.warn("Cannot reset {}: {}", FILE, e.getMessage());
            }
        }
    }

    /**
     * Chooses who shares values with whom. {@code @chain:<id>} on a scenario (or its feature) always wins: every
     * scenario with the same id shares values, whatever thread it runs on. Otherwise {@code capture.scope}:
     * {@code run} (default, everything shares), {@code feature} (one feature file), {@code thread} (one worker thread)
     * or {@code scenario} (nothing is shared).
     */
    public static String scopeFor(java.util.Collection<String> tags, String featureUri, String scenarioId) {
        for (String t : tags) {
            if (t.startsWith("@chain:") && t.length() > 7) {
                return "chain:" + t.substring(7);
            }
        }
        return switch (System.getProperty("capture.scope", "run").toLowerCase(java.util.Locale.ROOT)) {
            case "feature" -> "feature:" + featureUri;
            case "thread" -> "thread:" + Thread.currentThread().getName();
            case "scenario" -> "scenario:" + scenarioId;
            default -> "run";
        };
    }

    /** Called at the start of each scenario, before any step. */
    public static void useScope(String scope) {
        SCOPE.set(scope == null || scope.isBlank() ? "run" : scope);
    }

    public static String scope() {
        return SCOPE.get();
    }

    private static Map<String, List<String>> bucket() {
        return RUN.computeIfAbsent(SCOPE.get(), k -> new java.util.concurrent.ConcurrentHashMap<>());
    }

    private static String esc(String v) {
        return v.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unesc(String v) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\' && i + 1 < v.length()) {
                char n = v.charAt(++i);
                b.append(n == 't' ? '\t' : n == 'n' ? '\n' : n == 'r' ? '\r' : n);
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static void persist(String name, String value) {
        persist(SCOPE.get(), name, value);
    }

    private static void persist(String scope, String name, String value) {
        synchronized (FILE_LOCK) {
            try {
                java.nio.file.Files.createDirectories(FILE.toAbsolutePath().getParent());
                java.nio.file.Files.writeString(FILE, esc(scope) + "\t" + esc(name) + "\t" + esc(value) + System.lineSeparator(),
                        java.nio.charset.StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException e) {
                LOG.warn("Cannot save captured value '{}' for a rerun: {}", name, e.getMessage());
            }
        }
    }

    private static void load() {
        synchronized (FILE_LOCK) {
            if (!java.nio.file.Files.isRegularFile(FILE)) {
                return;
            }
            try {
                for (String line : java.nio.file.Files.readAllLines(FILE, java.nio.charset.StandardCharsets.UTF_8)) {
                    String[] c = line.split("\t", -1);
                    if (c.length == 3 && SECRET_ROW.equals(unesc(c[0]))) {
                        SECRET_NAMES.add(unesc(c[1]));
                    } else if (c.length == 3) {
                        RUN.computeIfAbsent(unesc(c[0]), k -> new java.util.concurrent.ConcurrentHashMap<>())
                                .computeIfAbsent(unesc(c[1]), k -> java.util.Collections.synchronizedList(new ArrayList<>()))
                                .add(unesc(c[2]));
                    }
                }
                LOG.info("Reusing captured values from the earlier attempt: {}", RUN.keySet());
            } catch (java.io.IOException e) {
                LOG.warn("Cannot read {}: {}", FILE, e.getMessage());
            }
        }
    }

    /**
     * Reads a captured-values file written by a test run (for the GUI, which is a different process from the tests).
     * One row per capture, in order: scope, name, value.
     */
    public static List<String[]> readFile(java.nio.file.Path file) {
        List<String[]> rows = new ArrayList<>();
        synchronized (FILE_LOCK) {
            if (!java.nio.file.Files.isRegularFile(file)) {
                return rows;
            }
            try {
                for (String line : java.nio.file.Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                    String[] c = line.split("\t", -1);
                    if (c.length == 3) {
                        rows.add(new String[] {unesc(c[0]), unesc(c[1]), unesc(c[2])});
                    }
                }
            } catch (java.io.IOException e) {
                LOG.warn("Cannot read {}: {}", file, e.getMessage());
            }
        }
        return rows;
    }

    private static final java.util.Set<String> SECRET_NAMES = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Marks that rows in the values file carry in the scope column: the name in the name column is secret. */
    public static final String SECRET_ROW = "@secret";

    /** A name is secret when marked, or when it is a part of a marked one ({@code pwd} also covers {@code pwd.code}). */
    public static boolean isSecretName(String name, java.util.Set<String> secretNames) {
        for (String s : secretNames) {
            if (name.equals(s) || name.startsWith(s + ".")) {
                return true;
            }
        }
        return false;
    }

    /** Hides every value captured under this name (and its {@code .severity}-style parts) in the report, log and GUI. */
    public static void markSecret(String name) {
        if (name != null && !name.isBlank() && SECRET_NAMES.add(name)) {
            persist(SECRET_ROW, name, "");
        }
    }

    public static java.util.Set<String> secretNamesIn(List<String[]> rows) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String[] r : rows) {
            if (SECRET_ROW.equals(r[0])) {
                out.add(r[1]);
            }
        }
        return out;
    }

    private CapturedValues() {
    }

    public static void record(String name, String label, String value, String source, String where) {
        Captured c = new Captured(name, label, value, source, where == null ? "" : where);
        CURRENT.get().put(name, c);
        bucket().computeIfAbsent(name, k -> java.util.Collections.synchronizedList(new ArrayList<>())).add(value);
        persist(name, value);
        LOG.info("Captured '{}' = '{}' (field '{}', {})", name, display(name, value), label, source);
        String line = "CAPTURED " + name + " = " + display(name, value) + "   (field '" + label + "')";
        ScenarioContext.sink().ifPresent(s -> s.attach(line.getBytes(java.nio.charset.StandardCharsets.UTF_8), "text/plain", "captured-" + name));
    }

    /** The latest value under {@code name}, or the nth ({@code name[2]}, 1-based) or {@code name[last]}. */
    public static java.util.Optional<String> get(String ref) {
        String name = ref;
        String index = null;
        int br = ref.indexOf('[');
        if (br > 0 && ref.endsWith("]")) {
            name = ref.substring(0, br);
            index = ref.substring(br + 1, ref.length() - 1).trim();
        }
        List<String> values = bucket().get(name);
        if (values == null || values.isEmpty()) {
            return java.util.Optional.empty();
        }
        synchronized (values) {
            if (index == null || index.equals("last")) {
                return java.util.Optional.of(values.get(values.size() - 1));
            }
            if (index.equals("count")) {
                return java.util.Optional.of(String.valueOf(values.size()));
            }
            try {
                int n = Integer.parseInt(index);
                return n >= 1 && n <= values.size() ? java.util.Optional.of(values.get(n - 1)) : java.util.Optional.empty();
            } catch (NumberFormatException e) {
                return java.util.Optional.empty();
            }
        }
    }

    public static List<Captured> all() {
        return new ArrayList<>(CURRENT.get().values());
    }

    public static boolean any() {
        return !CURRENT.get().isEmpty();
    }

    /** End of a scenario: its report list is reset, the run-wide values stay for the next scenario. */
    public static void clear() {
        CURRENT.remove();
        SCOPE.remove();
    }

    /** Forgets every value of the run. Tests only. */
    public static void clearRun() {
        CURRENT.remove();
        SCOPE.remove();
        RUN.clear();
        SECRET_NAMES.clear();
    }

    /**
     * Replaces every {@code {name}}, {@code {name[2]}}, {@code {name[last]}} or {@code {name[count]}} with the
     * captured value, and every date or arithmetic placeholder such as {@code {today+1}} or {@code {req+1}} with its
     * result (see {@link Expressions}). A placeholder with no value fails the step with a clear message, unless
     * {@code capture.strict=false}, in which case it is left as written with a warning.
     */
    public static String resolve(String text) {
        if (text == null || text.indexOf('{') < 0) {
            return text;
        }
        String[] missing = new String[1];
        String out = substitute(text, missing);
        if (missing[0] != null) {
            if (!"false".equalsIgnoreCase(System.getProperty("capture.strict", "true"))) {
                throw new IllegalStateException("No captured value for {" + missing[0] + "}. Captured so far: "
                        + bucket().keySet() + ". Capture it in an earlier step or scenario that runs in this same run, or"
                        + " set it with: the user sets the value \"name\" to \"value\".");
            }
            LOG.warn("No captured value for '{}'; the text is used as written", missing[0]);
        }
        return out;
    }

    /** Like {@link #resolve} but empty (instead of failing) when any {@code {name}} has no value. */
    public static java.util.Optional<String> tryResolve(String text) {
        if (text == null || text.indexOf('{') < 0) {
            return java.util.Optional.ofNullable(text);
        }
        String[] missing = new String[1];
        String out = substitute(text, missing);
        return missing[0] != null ? java.util.Optional.empty() : java.util.Optional.of(out);
    }

    /**
     * Walks the text once. A {@code {...}} is resolved inside out ({@code {total-{fee}}}); what a variable resolves to is
     * never scanned again. The first unresolvable name is reported in {@code missing[0]} and the placeholder is kept.
     */
    private static String substitute(String text, String[] missing) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            int end = c == '{' ? closing(text, i) : -1;
            if (end < 0) {
                out.append(c);
                i++;
                continue;
            }
            String inner = text.substring(i + 1, end);
            String[] innerMissing = new String[1];
            String content = inner.indexOf('{') >= 0 ? substitute(inner, innerMissing) : inner;
            java.util.Optional<String> value = innerMissing[0] != null ? java.util.Optional.empty() : placeholder(content, missing);
            if (innerMissing[0] != null && missing[0] == null) {
                missing[0] = innerMissing[0];
            }
            out.append(value.orElse(text.substring(i, end + 1)));
            i = end + 1;
        }
        return out.toString();
    }

    /** Index of the } that closes the { at {@code open}, or -1. */
    private static int closing(String text, int open) {
        int depth = 0;
        for (int j = open; j < text.length(); j++) {
            if (text.charAt(j) == '{') {
                depth++;
            } else if (text.charAt(j) == '}' && --depth == 0) {
                return j;
            }
        }
        return -1;
    }

    /** A captured name, else a date or arithmetic expression; empty (and {@code missing} set) when a name has no value. */
    private static java.util.Optional<String> placeholder(String content, String[] missing) {
        if (PLACEHOLDER.matcher("{" + content + "}").matches()) {
            java.util.Optional<String> v = get(content);
            if (v.isPresent()) {
                return v;
            }
        }
        try {
            java.util.Optional<String> v = Expressions.evaluate(content, CapturedValues::get);
            if (v.isPresent()) {
                return v;
            }
        } catch (Expressions.MissingVariable e) {
            if (missing[0] == null) {
                missing[0] = e.name();
            }
            return java.util.Optional.empty();
        }
        if (PLACEHOLDER.matcher("{" + content + "}").matches()) {
            if (missing[0] == null) {
                missing[0] = content;
            }
        }
        return java.util.Optional.empty(); // not a placeholder: left as typed
    }

    /**
     * What may be shown for a captured value in the report, the log and the GUI. A name that looks like a secret
     * (password, secret, token) is hidden completely; any registered secret inside another value is masked. Later steps
     * still use the real value.
     */
    public static String display(String name, String value) {
        return display(name, value, SECRET_NAMES);
    }

    /** Same, for a list of secret names read from a run's file (the GUI is a different process from the tests). */
    public static String display(String name, String value, java.util.Set<String> secretNames) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        return com.centroid.testautomation.core.report.SecretMasker.isSecretKey(name) || isSecretName(name, secretNames)
                ? "******" : com.centroid.testautomation.core.report.SecretMasker.mask(value);
    }

    /** JSON for the HTML report: {@code {"values":[{"name","label","value","source","where"}]}}. */
    public static String reportJson() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Captured c : CURRENT.get().values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.name());
            m.put("label", c.label());
            m.put("value", display(c.name(), c.value()));
            m.put("source", c.source());
            m.put("where", c.where());
            rows.add(m);
        }
        return new Json().toJson(Map.of("values", rows));
    }
}
