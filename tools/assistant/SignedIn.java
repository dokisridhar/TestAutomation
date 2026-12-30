import com.centroid.testautomation.core.config.ConfigManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.microsoft.playwright.Page;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {logged_in_user}: who is signed in to the application. The name is read from the web page after sign-in, by the
 * pattern signed-in.json gives for the application, and remembered for each Forms window opened from that sign-in.
 * A window opened some other way has no page to read, so the sign-in user name stands for it.
 */
class SignedIn {
    static final String NAME = "logged_in_user", TOKEN = "{" + NAME + "}";
    static final String PROMPT = "When the person means the one who is signed in (me, my, myself, the current or logged "
            + "in user) as a value, write " + TOKEN + ". ";
    static final Path PATTERNS = Path.of("tools/assistant/signed-in.json"), WINDOWS = Path.of(".ta-profile/signed-in.json"),
            SETTINGS = Path.of(".ta-profile/assistant-settings.json");

    static String web = ""; // the name the page showed at this program's own sign-in

    /** The name the page text shows; "" when the pattern finds none. */
    static String find(String text, String pattern) {
        if (pattern.isEmpty()) return "";
        Matcher m = Pattern.compile(pattern).matcher(text);
        return m.find() ? m.group(1).strip() : "";
    }

    static JsonObject json(Path file) {
        try {
            return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        } catch (IOException | RuntimeException none) {
            return new JsonObject();
        }
    }

    static String text(JsonObject from, String key) {
        return from.has(key) ? from.get(key).getAsString() : "";
    }

    static String pattern() {
        return text(json(PATTERNS), System.getProperty("app.id", "ebs"));
    }

    /** Reads the signed-in page, which may still be drawing its header. */
    static void read(Page page) {
        web = "";
        String pattern = pattern();
        if (pattern.isEmpty()) return;
        try {
            for (int i = 0; i < 20 && web.isEmpty(); i++) {
                web = find(page.locator("body").innerText(), pattern);
                if (web.isEmpty()) page.waitForTimeout(500);
            }
        } catch (com.microsoft.playwright.PlaywrightException unread) { // the sign-in name is used instead
        }
        if (web.isEmpty()) System.out.println("The page does not show who is signed in.");
        else System.out.println("Signed in as " + web);
    }

    /** Keeps the name for a Forms window, and drops the windows that have closed. */
    static void remember(String pid) {
        JsonObject all = json(WINDOWS);
        for (String old : List.copyOf(all.keySet()))
            if (ProcessHandle.of(Long.parseLong(old)).isEmpty()) all.remove(old);
        if (web.isEmpty()) all.remove(pid); // the number may have been another window's before
        else all.addProperty(pid, web);
        try {
            Files.createDirectories(WINDOWS.getParent());
            Files.writeString(WINDOWS, all.toString());
        } catch (IOException e) {
            System.out.println("Who is signed in was not kept: " + e.getMessage());
        }
    }

    /** The name read for this window, or "". */
    static String ofWindow(String pid) {
        return pid == null ? "" : text(json(WINDOWS), pid);
    }

    /** The sign-in user name, as the page of the assistant or else the configuration gives it. */
    static String configured() {
        String name = text(json(SETTINGS), "username");
        if (name.isBlank()) name = ConfigManager.getInstance().get("app.username", "");
        return name.strip().toUpperCase(Locale.ROOT);
    }
}
