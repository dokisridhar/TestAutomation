import java.io.IOException;
import java.nio.file.*;
import java.util.List;

/**
 * Where skill files are. A skill is skills/<id>.json with its notes in skills/<id>.md; a workflow is the same pair in
 * workflows/; shared/forms.md and shared/web.md are the notes every skill of that kind gets. Ids are unique across
 * skills and workflows.
 */
final class Store {
    static final Path HOME = Path.of("tools/assistant");
    static final List<String> FOLDERS = List.of("skills", "workflows");

    /**
     * Moves what an earlier version saved under its old names, so that History, settings and saved pages are still
     * there. What is already under a new name is never overwritten.
     */
    static void migrate() {
        try { // logs and plans; History reads the runs kept here too
            move(Path.of("target/vision-agent"), Path.of("target/assistant"));
        } catch (IOException e) {
            System.out.println("Not moved to its new name: target/vision-agent (" + e.getMessage() + ")");
        }
        for (String name : new String[] {"runs", "pages", "settings.json"})
            try {
                move(Path.of(".ta-profile/vision-" + name), Path.of(".ta-profile/assistant-" + name));
            } catch (IOException e) {
                System.out.println("Not moved to its new name: .ta-profile/vision-" + name + " (" + e.getMessage() + ")");
            }
    }

    private static void move(Path from, Path to) throws IOException {
        if (!Files.exists(from)) return;
        if (!Files.exists(to)) {
            Files.move(from, to);
        } else if (Files.isDirectory(from)) {
            try (var all = Files.list(from)) {
                for (Path one : all.toList()) if (!Files.exists(to.resolve(one.getFileName()))) Files.move(one, to.resolve(one.getFileName()));
            }
            try (var left = Files.list(from)) {
                if (left.findAny().isEmpty()) Files.delete(from);
            }
        }
    }

    static boolean isShared(String id) {
        return id.equals("forms") || id.equals("web");
    }

    /** The .json of an existing skill or workflow; of a new skill when there is none. */
    static Path definition(String id) {
        Path flow = HOME.resolve("workflows/" + id + ".json");
        return Files.exists(flow) ? flow : HOME.resolve("skills/" + id + ".json");
    }

    /** The skill a written task names on a "Skill: name" line; empty when it names none. */
    static String named(String task) {
        var line = java.util.regex.Pattern.compile("(?im)^\\s*skill\\s*:\\s*([a-z0-9-]+)\\s*$").matcher(task);
        return line.find() ? line.group(1).toLowerCase() : "";
    }

    static Path notes(String id) {
        return isShared(id) ? HOME.resolve("shared/" + id + ".md") : definition(id).resolveSibling(id + ".md");
    }
}
