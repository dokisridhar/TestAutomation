import com.centroid.testautomation.core.forms.StatusBarMessage;
import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Which Forms status line codes stop a run. messages.json says for each code: "information" and "warning" let the run
 * carry on, "error" stops it, and so does a code that is not listed.
 */
final class Messages {
    static final Path FILE = Path.of("tools/vision-agent/messages.json");

    static JsonArray list() throws IOException {
        return JsonParser.parseString(Files.readString(FILE)).getAsJsonArray();
    }

    /** The codes that do not stop a run. */
    static Set<String> passing() {
        Set<String> codes = new HashSet<>(StatusBarMessage.DEFAULT_INFO_CODES);
        try {
            for (JsonElement e : list()) {
                JsonObject m = e.getAsJsonObject();
                if (!m.get("level").getAsString().equals("error")) codes.add(m.get("code").getAsString());
            }
        } catch (IOException | RuntimeException bad) { // an unreadable list must not let an error through
            System.err.println("messages.json could not be read: " + bad.getMessage());
        }
        return Set.copyOf(codes);
    }

    /** The list, with how often each code showed in the runs kept on this computer; unlisted ones are added. */
    static JsonArray seen(Path runs) throws IOException {
        Map<String, JsonObject> all = new LinkedHashMap<>();
        for (JsonElement e : list()) {
            JsonObject m = e.getAsJsonObject();
            m.addProperty("seen", 0);
            all.put(m.get("code").getAsString(), m);
        }
        if (Files.isDirectory(runs)) try (var dirs = Files.newDirectoryStream(runs, "hybrid-*")) {
            for (Path dir : dirs) {
                Path log = dir.resolve("run.log");
                if (!Files.exists(log)) continue;
                for (String line : new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                    if (!line.startsWith("   status bar: ")) continue;
                    var coded = StatusBarMessage.parse(line.substring(15));
                    if (coded.isEmpty() || coded.get().code().isEmpty()) continue;
                    JsonObject m = all.computeIfAbsent(coded.get().code(), code -> {
                        JsonObject n = new JsonObject();
                        n.addProperty("code", code);
                        n.addProperty("level", "error");
                        n.addProperty("text", coded.get().text());
                        n.addProperty("meaning", "Not in the list yet, so it stops the run.");
                        n.addProperty("seen", 0);
                        return n;
                    });
                    m.addProperty("seen", m.get("seen").getAsInt() + 1);
                }
            }
        }
        JsonArray out = new JsonArray();
        all.values().forEach(out::add);
        return out;
    }
}
