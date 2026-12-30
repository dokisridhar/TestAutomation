import java.nio.file.*;
import java.util.List;

/**
 * Where skill files are. A skill is skills/<id>.json with its notes in skills/<id>.md; a workflow is the same pair in
 * workflows/; shared/forms.md and shared/web.md are the notes every skill of that kind gets. Ids are unique across
 * skills and workflows.
 */
final class Store {
    static final Path HOME = Path.of("tools/vision-agent");
    static final List<String> FOLDERS = List.of("skills", "workflows");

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
