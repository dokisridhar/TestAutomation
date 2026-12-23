package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.Json;
import com.centroid.testautomation.core.forms.FieldNames;
import com.centroid.testautomation.core.forms.FormsSnapshot;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps, for every Forms window seen while recording, the names Forms gives its fields, their values, their positions,
 * the prompt painted beside them (read by OCR) and a picture of the window. It is scanned again whenever something
 * changes, so the list is already saved when the window closes. Files are under {@code recordings/<name>/screens/},
 * which is not in Git: the values are business data.
 */
public final class ScreenScan implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ScreenScan.class);

    /** One field or button of a screen. {@code seen} is false for one found earlier and no longer showing (a tab). */
    public record Field(String kind, String name, String prompt, String value, int x, int y, int width, int height,
                        int rows, boolean seen) {
    }

    public record Screen(String window, String image, int width, int height, List<Field> fields) {
    }

    /** A word OCR found, in the window's own coordinates. */
    record Word(int left, int top, int width, int height, String text) {
    }

    private final Path folder;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "screen-scan");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, String> last = new LinkedHashMap<>();

    public ScreenScan(Path recording) {
        this.folder = recording.resolve("screens");
    }

    /**
     * Saves what changed since the last scan. The screen picture is taken here and read in the background.
     *
     * @param bounds  the Forms window on the desktop (x, y, width, height in screen points)
     * @param desktop takes the desktop picture, only called when something changed
     * @param force   scan even when nothing changed (the Scan button)
     * @return the number of screens being saved
     */
    public int scan(FormsSnapshot snapshot, int[] bounds, Supplier<java.util.Optional<byte[]>> desktop, boolean force) {
        String front = snapshot.elements().stream().filter(FormsSnapshot.Element::focused)
                .map(FormsSnapshot.Element::window).findFirst().orElse(null);
        Map<String, List<Field>> changed = new LinkedHashMap<>();
        fields(snapshot).forEach((window, list) -> {
            String signature = list.toString() + window.equals(front);
            if (force || !signature.equals(last.get(window))) {
                last.put(window, signature);
                changed.put(window, list);
            }
        });
        if (changed.isEmpty()) {
            return 0;
        }
        // only the window in front is certainly not covered by another one, so only it gets a picture and prompts
        byte[] png = front != null && changed.containsKey(front) && bounds != null ? desktop.get().orElse(null) : null;
        worker.submit(() -> changed.forEach((window, list) -> {
            try {
                save(window, list, window.equals(front) ? png : null, bounds);
            } catch (IOException | RuntimeException e) {
                LOG.warn("Could not save the fields of '{}': {}", window, e.getMessage());
            }
        }));
        return changed.size();
    }

    /** The fields of each window; the rows of a grid are one entry. Secret values are left out. */
    static Map<String, List<Field>> fields(FormsSnapshot snapshot) {
        Map<String, Map<String, Field>> byWindow = new LinkedHashMap<>();
        snapshot.elements().stream()
                .filter(e -> List.of("FIELD", "LIST", "CHECK", "BUTTON", "TAB").contains(e.kind()))
                .filter(e -> e.label() != null && !e.label().isBlank() && e.window() != null && !e.window().isBlank())
                .sorted(Comparator.comparingInt(FormsSnapshot.Element::y).thenComparingInt(FormsSnapshot.Element::x))
                .forEach(e -> {
                    String name = FormsSnapshot.baseLabel(e.label());
                    String value = SecretLabels.looksSecret(name) || "BUTTON".equals(e.kind()) || e.text() == null
                            ? "" : e.text().trim();
                    byWindow.computeIfAbsent(e.window(), w -> new LinkedHashMap<>()).merge(e.kind() + "|" + name,
                            new Field(e.kind(), name, "", value, e.x(), e.y(), e.width(), e.height(), 1, true),
                            (a, b) -> new Field(a.kind(), a.name(), "", a.value().isEmpty() ? b.value() : a.value(),
                                    a.x(), a.y(), a.width(), a.height(), a.rows() + 1, true));
                });
        Map<String, List<Field>> out = new LinkedHashMap<>();
        byWindow.forEach((w, m) -> out.put(w, new ArrayList<>(m.values())));
        return out;
    }

    /**
     * The text painted as this field's prompt: the words just left of it on the same line, or, for a grid column,
     * the words just above it. Empty when there is none, for example when another field is in between.
     */
    static String promptFor(Field f, List<Field> all, List<Word> words) {
        if (!"FIELD".equals(f.kind()) && !"LIST".equals(f.kind())) {
            return "";
        }
        if (f.rows() > 1) {
            return words.stream()
                    .filter(w -> w.top() + w.height() <= f.y() + 2 && f.y() - (w.top() + w.height()) < 30)
                    .filter(w -> w.left() < f.x() + f.width() && w.left() + w.width() > f.x())
                    .sorted(Comparator.comparingInt(Word::left)).map(Word::text)
                    .reduce((a, b) -> a + " " + b).orElse("");
        }
        int middle = f.y() + f.height() / 2;
        // nothing left of the nearest field on the same line belongs to this one
        int wall = all.stream()
                .filter(o -> o != f && o.seen() && Math.abs(o.y() + o.height() / 2 - middle) < f.height() / 2)
                .mapToInt(o -> o.x() + o.width()).filter(right -> right <= f.x()).max().orElse(0);
        List<Word> line = words.stream()
                .filter(w -> Math.abs(w.top() + w.height() / 2 - middle) <= f.height() / 2)
                .filter(w -> w.left() >= wall - 2 && w.left() + w.width() <= f.x() + 2)
                .sorted(Comparator.comparingInt(Word::left).reversed()).toList();
        StringBuilder prompt = new StringBuilder();
        int edge = f.x();
        for (Word w : line) {
            if (edge - (w.left() + w.width()) > (prompt.isEmpty() ? 30 : 12)) {
                break;
            }
            prompt.insert(0, w.text() + " ");
            edge = w.left();
        }
        return prompt.toString().trim();
    }

    private void save(String window, List<Field> now, byte[] png, int[] bounds) throws IOException {
        Files.createDirectories(folder);
        String slug = NameUtil.slug(FieldNames.baseWindow(window));
        Path file = folder.resolve(slug + ".json");
        Screen old = read(file);
        String image = old == null ? "" : old.image();
        List<Word> words = List.of();
        if (png != null) {
            BufferedImage desktop = ImageIO.read(new ByteArrayInputStream(png));
            double scale = desktop.getWidth() / (double) Math.max(1, java.awt.Toolkit.getDefaultToolkit().getScreenSize().width);
            int x = Math.max(0, (int) (bounds[0] * scale));
            int y = Math.max(0, (int) (bounds[1] * scale));
            BufferedImage crop = desktop.getSubimage(x, y,
                    Math.min(desktop.getWidth() - x, (int) (bounds[2] * scale)),
                    Math.min(desktop.getHeight() - y, (int) (bounds[3] * scale)));
            image = slug + ".png";
            ImageIO.write(crop, "png", folder.resolve(image).toFile());
            words = ocr(folder.resolve(image), scale);
        }
        Map<String, Field> merged = new LinkedHashMap<>();
        if (old != null) {
            old.fields().forEach(f -> merged.put(f.kind() + "|" + f.name(), new Field(f.kind(), f.name(), f.prompt(),
                    f.value(), f.x(), f.y(), f.width(), f.height(), f.rows(), false)));
        }
        for (Field f : now) {
            Field before = merged.get(f.kind() + "|" + f.name());
            String prompt = words.isEmpty() ? "" : promptFor(f, now, words);
            if (prompt.isEmpty() && before != null) {
                prompt = before.prompt();
            }
            String value = f.value().isEmpty() && before != null ? before.value() : f.value();
            merged.put(f.kind() + "|" + f.name(), new Field(f.kind(), f.name(), prompt, value, f.x(), f.y(),
                    f.width(), f.height(), f.rows(), true));
        }
        Screen screen = new Screen(window, image, bounds == null ? 0 : bounds[2], bounds == null ? 0 : bounds[3],
                new ArrayList<>(merged.values()));
        Path tmp = folder.resolve(slug + ".tmp");
        Files.writeString(tmp, new Json().toJson(screen));
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static List<Word> ocr(Path image, double scale) {
        List<Word> out = new ArrayList<>();
        try {
            Process p = new ProcessBuilder("tesseract", image.toAbsolutePath().toString(), "stdout", "--psm", "11", "tsv")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String tsv = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(20, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return out;
            }
            for (String row : tsv.split("\n")) {
                String[] c = row.split("\t", -1);
                if (c.length >= 12 && "5".equals(c[0]) && !c[11].isBlank() && c[11].matches(".*[\\p{L}\\p{N}].*")) {
                    out.add(new Word((int) (Integer.parseInt(c[6]) / scale), (int) (Integer.parseInt(c[7]) / scale),
                            (int) (Integer.parseInt(c[8]) / scale), (int) (Integer.parseInt(c[9]) / scale), c[11].trim()));
                }
            }
        } catch (IOException | NumberFormatException e) {
            LOG.debug("Screen prompts were not read (is Tesseract on PATH?): {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out;
    }

    private static Screen read(Path file) {
        try {
            return Files.isRegularFile(file) ? new Json().toType(Files.readString(file), Screen.class) : null;
        } catch (IOException | RuntimeException e) {
            LOG.debug("Unreadable screen file {}: {}", file, e.getMessage());
            return null;
        }
    }

    /** The saved screens of a recording, by window title. */
    public static List<Screen> load(Path recording) throws IOException {
        Path folder = recording.resolve("screens");
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (var files = Files.list(folder)) {
            return files.filter(f -> f.toString().endsWith(".json")).sorted().map(ScreenScan::read)
                    .filter(java.util.Objects::nonNull).toList();
        }
    }

    /**
     * Steps that name a field the scanned window does not have. A window that was never scanned gives no warning.
     * Only steps that type into or read a field are checked.
     */
    public static List<RecordingLint.Issue> check(List<Action> steps, List<Screen> screens, Path project) {
        List<RecordingLint.Issue> out = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Action a = steps.get(i);
            if (!a.isForms() || a.label().isBlank()
                    || (a.type() != Action.Type.ENTER && a.type() != Action.Type.CAPTURE)) {
                continue;
            }
            String window = FieldNames.baseWindow(a.window()).toLowerCase(java.util.Locale.ROOT);
            List<Screen> matching = screens.stream()
                    .filter(s -> !window.isEmpty()
                            && FieldNames.baseWindow(s.window()).toLowerCase(java.util.Locale.ROOT).contains(window))
                    .toList();
            if (matching.isEmpty()) {
                continue;
            }
            String label = FieldNames.lookup(project, a.window(), a.label()).orElse(a.label());
            String wanted = FormsSnapshot.baseLabel(label).toLowerCase(java.util.Locale.ROOT);
            if (matching.stream().flatMap(s -> s.fields().stream())
                    .noneMatch(f -> f.name().toLowerCase(java.util.Locale.ROOT).contains(wanted))) {
                out.add(new RecordingLint.Issue("UNKNOWN_FIELD", "warn", i + 1, i + 1, "No field called \"" + a.label()
                        + "\" was seen on \"" + matching.get(0).window() + "\". Open Screen fields and pick the name, "
                        + "or confirm which field that prompt belongs to.", ""));
            }
        }
        return out;
    }

    @Override
    public void close() {
        worker.shutdown();
        try {
            if (!worker.awaitTermination(30, TimeUnit.SECONDS)) {
                LOG.warn("Some screen fields were still being saved");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
