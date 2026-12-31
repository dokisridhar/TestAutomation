import com.centroid.testautomation.core.forms.FormsAgentClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * What is on the live Forms screen that the normal snapshot does not tell. Read-only. Prints names, tooltips, classes and
 * counts, never field values, and saves nothing. Do not run it while a run or a recording is active.
 *
 * <p>{@code java -cp 'target/classes:src/test/resources:target/lib/*' tools/assistant/Inspect.java}
 */
public class Inspect {

    /** One line of the agent's INSPECT answer. */
    record Item(boolean painted, String type, String role, String name, String tip, int x, int y, int width, int height,
                boolean seen, boolean wholly, boolean enabled, String editable, int actions) {

        static Item parse(String line) {
            String[] c = line.split("\t", -1);
            if (c.length < 22 || !(c[0].equals("NODE") || c[0].equals("PART"))) return null;
            int w = Integer.parseInt(c[9]), h = Integer.parseInt(c[10]);
            int vw = Integer.parseInt(c[13]), vh = Integer.parseInt(c[14]);
            return new Item(c[0].equals("PART"), c[2], c[3], c[4], c[6], Integer.parseInt(c[7]), Integer.parseInt(c[8]),
                    w, h, vw > 0 && vh > 0, vw == w && vh == h, Boolean.parseBoolean(c[15]), c[16],
                    Integer.parseInt(c[21]));
        }

        String shortType() {
            return type.substring(type.lastIndexOf('.') + 1);
        }

        /** A grid cell names itself with what it holds: that part is never printed. */
        String called() {
            return (!name.isBlank() ? name : tip).replaceFirst("(?s)Cell value.*", "Cell value (not shown)");
        }
    }

    public static void main(String[] args) throws Exception {
        var agent = FormsAgentClient.getInstance();
        var connect = FormsAgentClient.class.getDeclaredMethod("connect");
        var request = FormsAgentClient.class.getDeclaredMethod("request",
                Class.forName(FormsAgentClient.class.getName() + "$Connection"), String.class);
        connect.setAccessible(true);
        request.setAccessible(true);
        Optional<?> connection = (Optional<?>) connect.invoke(agent);
        if (connection.isEmpty()) {
            System.out.println("No Forms client found. Open a form first.");
            System.exit(1);
        }
        @SuppressWarnings("unchecked")
        List<String> inspected = (List<String>) request.invoke(agent, connection.get(), "INSPECT");
        if (inspected.stream().anyMatch(l -> l.startsWith("ERROR unknown command"))) {
            System.out.println("This Forms client still has the earlier agent. Close Forms, open it again, then run this.");
            System.exit(1);
        }
        @SuppressWarnings("unchecked")
        List<String> painted = (List<String>) request.invoke(agent, connection.get(), "TOOLS");
        @SuppressWarnings("unchecked")
        List<String> snapshot = new ArrayList<>((List<String>) request.invoke(agent, connection.get(), "SNAPSHOT"));
        snapshot.addAll(agent.tabs()); // tab pages, toolbar buttons and other lists are answered by commands of their own
        snapshot.addAll(painted);
        inspected.stream().filter(l -> l.startsWith("ERROR")).forEach(System.out::println);
        System.out.println(report(inspected, snapshot));
        System.out.println("\nToolbar buttons and list entries by name:");
        painted.stream().map(l -> l.split("\t", -1)).filter(c -> c.length > 8)
                .forEach(c -> System.out.println("  " + c[0] + "  " + c[2] + (c[8].equals("true") ? "" : "  (disabled)")));
    }

    /** A name without its menu path and shortcut key: "File ALT F" and "File" are the same entry. */
    private static String plain(String name) {
        return name.substring(name.lastIndexOf('>') + 1).replaceFirst(" ALT \\w$", "").strip();
    }

    private static String byClass(List<String> types) {
        return types.isEmpty() ? "" : " " + types.stream()
                .collect(Collectors.groupingBy(t -> t, java.util.TreeMap::new, Collectors.counting()));
    }

    static String report(List<String> inspected, List<String> snapshot) {
        List<Item> items = new ArrayList<>();
        for (String line : inspected) {
            Item item = Item.parse(line);
            if (item != null) items.add(item);
        }
        // the snapshot's columns: kind, window, label, text, x, y, width, height, enabled, focused, className, role
        Set<String> reported = snapshot.stream().map(l -> l.split("\t", -1)).filter(c -> c.length > 10)
                .map(c -> c[10] + "@" + c[4] + "," + c[5]).collect(Collectors.toSet());
        // menu entries, list rows, status texts and tab pages are reported as lines of their own, not at a component's position
        Set<String> listed = snapshot.stream().map(l -> l.split("\t", -1))
                .filter(c -> c.length > 3 && c[0].matches("MENUITEM|ROW|STATUS|TABPAGE|TOOL|ENTRY|TREE|CELL"))
                .flatMap(c -> java.util.stream.Stream.of(c[2], c[3])).map(Inspect::plain).collect(Collectors.toSet());
        Map<String, int[]> perType = new LinkedHashMap<>();
        Map<String, Set<String>> missing = new LinkedHashMap<>();
        List<String> scrolledAway = new ArrayList<>(), readOnly = new ArrayList<>();
        for (Item i : items) {
            boolean in = reported.contains(i.type() + "@" + i.x() + "," + i.y());
            String key = (i.painted() ? "painted " + i.role() + " of " : "") + i.shortType();
            int[] n = perType.computeIfAbsent(key, k -> new int[2]);
            n[0]++;
            boolean byName = !i.called().isBlank() && listed.contains(plain(i.called()));
            if (in || byName) n[1]++;
            if (!in && !byName && i.seen() && (!i.called().isBlank() || i.actions() > 0)) {
                missing.computeIfAbsent(key, k -> new TreeSet<>()).add(i.called().isBlank() ? "(no name)" : i.called());
            }
            if (in && !i.painted() && !i.seen()) scrolledAway.add(i.shortType());
            if (in && !i.painted() && i.enabled() && i.editable().equals("false")) readOnly.add(i.shortType());
        }
        StringBuilder out = new StringBuilder("On screen: " + items.size() + " items. Class, on screen, in the snapshot:\n");
        perType.forEach((type, n) -> out.append("  ").append(type).append("  ").append(n[0]).append("  ").append(n[1]).append('\n'));
        out.append("\nNot in the snapshot, though named or clickable:\n");
        missing.forEach((type, names) -> out.append("  ").append(type).append(": ")
                .append(names.stream().limit(12).collect(Collectors.joining("; ")))
                .append(names.size() > 12 ? " (and " + (names.size() - 12) + " more)" : "").append('\n'));
        out.append("\nIn the snapshot but scrolled out of sight: ").append(scrolledAway.size()).append(byClass(scrolledAway))
                .append("\nIn the snapshot as enabled but read-only: ").append(readOnly.size()).append(byClass(readOnly));
        return out.toString();
    }
}
