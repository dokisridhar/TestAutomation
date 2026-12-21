package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.web.DriverManager;

import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.imageio.ImageIO;

import org.sikuli.script.Match;
import org.sikuli.script.Pattern;
import org.sikuli.script.Region;
import org.sikuli.script.Screen;

/**
 * Desktop CLI that lets coding agents (and people) see and drive the screen while building and
 * verifying Forms automation. Output is {@code key=value} lines; exit code 0 = success, 1 = not found /
 * failed, 2 = usage error. Actions that change the screen save a "before" screenshot first.
 *
 * <pre>
 *   info
 *   screenshot [--out file.png]
 *   crop --in shot.png --region x,y,w,h --name login/forms_window_anchor [--similarity 0.85] [--description "..."]
 *   find image.png [--similarity 0.85] [--timeout 5]
 *   click x y | click --image image.png [--similarity 0.85] [--timeout 5]
 *   type "text"
 *   key F4 [CTRL|SHIFT|ALT|CMD[+...]]
 * </pre>
 */
public final class DesktopAgentHelper {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private final PrintStream out;

    DesktopAgentHelper(PrintStream out) {
        this.out = out;
    }

    /** Source folder for the selected application's anchors, for example {@code src/test/resources/images/forms/ebs}. */
    private static Path imagesSrc() {
        return Paths.get("src", "test", "resources").resolve(ImageManifest.imagesRoot());
    }

    public static void main(String[] args) {
        int code;
        try {
            code = new DesktopAgentHelper(System.out).run(args);
        } catch (UsageException e) {
            System.err.println("error=" + e.getMessage());
            System.err.println(usage());
            code = 2;
        } catch (Exception e) {
            System.err.println("error=" + e.getClass().getSimpleName() + ": " + e.getMessage());
            code = 1;
        }
        System.exit(code);
    }

    int run(String[] args) throws IOException {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            out.println(usage());
            return args.length == 0 ? 2 : 0;
        }
        String command = args[0].toLowerCase(Locale.ROOT);
        Args a = Args.parse(args, 1);
        return switch (command) {
            case "info" -> info();
            case "screenshot" -> screenshot(a);
            case "crop" -> crop(a);
            case "find" -> find(a);
            case "click" -> click(a);
            case "type" -> type(a);
            case "key" -> key(a);
            default -> throw new UsageException("Unknown command '" + args[0] + "'");
        };
    }

    private int info() {
        out.println("os=" + JnlpLauncher.currentOs().name().toLowerCase(Locale.ROOT));
        out.println("java.version=" + System.getProperty("java.version"));
        out.println("headless=" + GraphicsEnvironment.isHeadless());
        out.println("display.scale.percent=" + Math.round(ImageManifest.currentDisplayScalePercent()));
        out.println("anchor.profile=" + AnchorProfile.current());
        if (!GraphicsEnvironment.isHeadless()) {
            try {
                Screen screen = SikuliManager.getInstance().screen();
                out.println("sikulix=ready");
                out.println("screen.size=" + screen.w + "x" + screen.h);
                out.println("screen.count=" + Screen.getNumberScreens());
            } catch (RuntimeException | LinkageError e) {
                out.println("sikulix=unavailable: " + e.getMessage());
                out.println("hint=" + sikuliHint());
            }
        }
        out.println("forms.launcher=" + JnlpLauncher.findLauncher().map(Path::toString).orElse("NOT FOUND"));
        out.println("downloads.dir=" + DriverManager.downloadDirectory());
        out.println("env.profile=" + ConfigManager.getInstance().environmentName());
        if (Math.round(ImageManifest.currentDisplayScalePercent()) != 100) {
            out.println("warning=Display scaling is not 100%; SikuliX anchors may not match reliably.");
        }
        if (SikuliManager.isUnsupportedAppleSilicon()) {
            out.println("warning=" + SikuliManager.APPLE_SILICON_HINT);
        }
        return 0;
    }

    private int screenshot(Args a) throws IOException {
        Path file = a.option("out").map(Paths::get).orElseGet(() -> defaultShotPath("screen"));
        BufferedImage image = SikuliManager.getInstance().captureScreen();
        write(image, file);
        out.println("screenshot=" + file.toAbsolutePath());
        out.println("size=" + image.getWidth() + "x" + image.getHeight());
        out.println("display.scale.percent=" + Math.round(ImageManifest.currentDisplayScalePercent()));
        return 0;
    }

    private int crop(Args a) throws IOException {
        Path in = Paths.get(a.required("in"));
        int[] r = parseRegion(a.required("region"));
        String name = a.required("name").replace('\\', '/');
        if (!name.toLowerCase(Locale.ROOT).endsWith(".png")) {
            name = name + ".png";
        }
        if (!name.contains("/")) {
            throw new UsageException("--name must include the module folder, e.g. login/forms_window_anchor");
        }
        BufferedImage source = ImageIO.read(in.toFile());
        if (source == null) {
            throw new UsageException("Not a readable image: " + in);
        }
        if (r[0] < 0 || r[1] < 0 || r[2] <= 0 || r[3] <= 0
                || r[0] + r[2] > source.getWidth() || r[1] + r[3] > source.getHeight()) {
            throw new UsageException("Region " + a.required("region") + " is outside the image ("
                    + source.getWidth() + "x" + source.getHeight() + ")");
        }
        Path target = imagesSrc().resolve(name);
        write(source.getSubimage(r[0], r[1], r[2], r[3]), target);

        Map<String, String> meta = new LinkedHashMap<>();
        meta.put("similarity", a.option("similarity")
                .orElse(String.valueOf(ConfigManager.getInstance().getDouble("forms.default.similarity", 0.85))));
        meta.put("resolution", source.getWidth() + "x" + source.getHeight());
        meta.put("scale", String.valueOf(Math.round(ImageManifest.currentDisplayScalePercent())));
        meta.put("os", JnlpLauncher.currentOs().name().toLowerCase(Locale.ROOT));
        a.option("theme").ifPresent(t -> meta.put("theme", t));
        meta.put("captured", LocalDate.now().toString());
        a.option("description").ifPresent(d -> meta.put("description", d));
        ImageManifest.record(imagesSrc().resolve(ImageManifest.MANIFEST_FILE), name, meta);

        out.println("anchor=" + target.toAbsolutePath());
        out.println("size=" + r[2] + "x" + r[3]);
        out.println("manifest=" + imagesSrc().resolve(ImageManifest.MANIFEST_FILE).toAbsolutePath());
        if (r[2] * r[3] > 300 * 150) {
            out.println("warning=Large anchor; smaller, unique crops match faster and more reliably.");
        }
        return 0;
    }

    private int find(Args a) {
        Path image = Paths.get(a.positional(0, "image"));
        Match match = locate(image, a);
        if (match == null) {
            out.println("found=false");
            return 1;
        }
        printMatch(match);
        return 0;
    }

    private int click(Args a) throws IOException {
        Region target;
        if (a.option("image").isPresent()) {
            Match match = locate(Paths.get(a.option("image").get()), a);
            if (match == null) {
                out.println("found=false");
                return 1;
            }
            printMatch(match);
            target = match;
        } else {
            int x = Integer.parseInt(a.positional(0, "x"));
            int y = Integer.parseInt(a.positional(1, "y"));
            target = new Region(x, y, 1, 1);
        }
        beforeShot("click");
        target.click();
        out.println("clicked=" + (target.x + target.w / 2) + "," + (target.y + target.h / 2));
        return 0;
    }

    private int type(Args a) throws IOException {
        String text = String.join(" ", a.positionals());
        if (text.isEmpty()) {
            throw new UsageException("type requires text");
        }
        beforeShot("type");
        SikuliManager.getInstance().screen().type(text);
        out.println("typed.length=" + text.length());
        return 0;
    }

    private int key(Args a) throws IOException {
        String key = a.positional(0, "key");
        String modifier = a.positionals().size() > 1 ? a.positionals().get(1) : null;
        beforeShot("key");
        Screen screen = SikuliManager.getInstance().screen();
        screen.type(SikuliManager.resolveKey(key), SikuliManager.resolveModifiers(modifier));
        out.println("key=" + (modifier == null ? "" : modifier.toUpperCase(Locale.ROOT) + "+") + key);
        return 0;
    }

    private Match locate(Path image, Args a) {
        if (!Files.isRegularFile(image)) {
            throw new UsageException("Image not found: " + image);
        }
        double similarity = Double.parseDouble(a.option("similarity")
                .orElse(String.valueOf(ConfigManager.getInstance().getDouble("forms.default.similarity", 0.85))));
        double timeout = Double.parseDouble(a.option("timeout").orElse("3"));
        Screen screen = SikuliManager.getInstance().screen();
        return screen.exists(new Pattern(image.toAbsolutePath().toString()).similar(similarity), timeout);
    }

    private void printMatch(Match m) {
        out.println("found=true");
        out.println("score=" + String.format(Locale.ROOT, "%.3f", m.getScore()));
        out.println("region=" + m.x + "," + m.y + "," + m.w + "," + m.h);
        out.println("center=" + (m.x + m.w / 2) + "," + (m.y + m.h / 2));
    }

    private void beforeShot(String action) throws IOException {
        Path file = defaultShotPath("before-" + action);
        write(SikuliManager.getInstance().captureScreen(), file);
        out.println("before.screenshot=" + file.toAbsolutePath());
    }

    private static String sikuliHint() {
        return switch (JnlpLauncher.currentOs()) {
            case MAC -> "Grant Accessibility and Screen Recording to your terminal/IDE in System Settings > "
                    + "Privacy & Security, then restart it.";
            case LINUX -> "Run inside an X11 session (Wayland is not supported) with OpenCV libraries installed.";
            case WINDOWS -> "Run in an unlocked, interactive desktop session (not as a service).";
        };
    }

    private static Path defaultShotPath(String prefix) {
        return ConfigManager.getInstance().getPath("agent.screenshot.dir", "target/agent-screenshots")
                .resolve(prefix + "-" + LocalDateTime.now().format(TS) + ".png");
    }

    private static void write(BufferedImage image, Path file) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (!ImageIO.write(image, "png", file.toFile())) {
            throw new IOException("No PNG writer available");
        }
    }

    static int[] parseRegion(String spec) {
        String[] parts = spec.split(",");
        if (parts.length != 4) {
            throw new UsageException("--region must be x,y,w,h");
        }
        int[] r = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                r[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new UsageException("--region must contain integers: " + spec);
            }
        }
        return r;
    }

    static String usage() {
        return String.join(System.lineSeparator(),
                "Usage: desktop-helper <command> [options]",
                "  info                                   Environment, display scale, Forms launcher",
                "  screenshot [--out file.png]            Full-screen PNG (default target/agent-screenshots/)",
                "  crop --in shot.png --region x,y,w,h --name <module>/<anchor> [--similarity 0.85]",
                "       [--description \"...\"] [--theme oracle]   Save anchor + update manifest.properties",
                "  find <image.png> [--similarity 0.85] [--timeout 3]",
                "  click <x> <y> | click --image <image.png> [--similarity 0.85] [--timeout 3]",
                "  type <text>",
                "  key <KEY> [MODIFIERS]                  e.g. key F4 | key s CTRL | key TAB SHIFT");
    }

    static final class UsageException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }

    /** Minimal {@code --name value} / positional argument parser. */
    static final class Args {
        private final Map<String, String> options = new HashMap<>();
        private final List<String> positionals = new ArrayList<>();

        static Args parse(String[] args, int start) {
            Args a = new Args();
            for (int i = start; i < args.length; i++) {
                String arg = args[i];
                if (arg.startsWith("--")) {
                    if (i + 1 >= args.length) {
                        throw new UsageException("Missing value for " + arg);
                    }
                    a.options.put(arg.substring(2), args[++i]);
                } else {
                    a.positionals.add(arg);
                }
            }
            return a;
        }

        java.util.Optional<String> option(String name) {
            return java.util.Optional.ofNullable(options.get(name));
        }

        String required(String name) {
            return option(name).orElseThrow(() -> new UsageException("Missing --" + name));
        }

        List<String> positionals() {
            return positionals;
        }

        String positional(int index, String name) {
            if (index >= positionals.size()) {
                throw new UsageException("Missing <" + name + ">");
            }
            return positionals.get(index);
        }
    }
}
