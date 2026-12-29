import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Earlier versions of a skill: versions/<id>/<n>.json holds its .json and .md as they were just before a change, with
 * when and why. The skill's own files are always the current version.
 */
final class Versions {
    static Path folder(String id) {
        return Store.HOME.resolve("versions/" + id);
    }

    static JsonObject now(String id) throws IOException {
        Path file = Store.definition(id), notes = Store.notes(id);
        JsonObject v = new JsonObject();
        v.addProperty("json", !Store.isShared(id) && Files.exists(file) ? Files.readString(file) : "");
        v.addProperty("notes", Files.exists(notes) ? Files.readString(notes) : "");
        return v;
    }

    static boolean same(JsonObject a, JsonObject b) {
        return a.get("json").equals(b.get("json")) && a.get("notes").equals(b.get("notes"));
    }

    static List<Integer> numbers(String id) throws IOException {
        List<Integer> all = new ArrayList<>();
        if (Files.isDirectory(folder(id))) try (var files = Files.newDirectoryStream(folder(id), "*.json")) {
            for (Path f : files) {
                String name = f.getFileName().toString().replace(".json", "");
                if (name.matches("\\d+")) all.add(Integer.parseInt(name));
            }
        }
        Collections.sort(all);
        return all;
    }

    static JsonObject get(String id, int n) throws IOException {
        return JsonParser.parseString(Files.readString(folder(id).resolve(n + ".json"))).getAsJsonObject();
    }

    /** Keeps what the skill is now, before it is changed. A new skill has nothing to keep. */
    static synchronized void keep(String id, String why) throws IOException {
        JsonObject v = now(id);
        if (v.get("json").getAsString().isEmpty() && (!Store.isShared(id) || v.get("notes").getAsString().isEmpty())) return;
        List<Integer> all = numbers(id);
        int last = all.isEmpty() ? 0 : all.get(all.size() - 1);
        if (last > 0 && same(v, get(id, last))) return;
        v.addProperty("time", java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        v.addProperty("why", why);
        Files.createDirectories(folder(id));
        Files.writeString(folder(id).resolve((last + 1) + ".json"), v.toString());
    }
}
