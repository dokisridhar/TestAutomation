import com.centroid.testautomation.core.forms.FormsAgentClient;
import java.time.LocalTime;

/**
 * Logs every change of the Forms mouse cursor, to see whether it shows when Forms is busy. Read-only.
 * Run from the project root after "mvn compile", then save a record in Forms:
 * java -cp "target/classes:src/test/resources:target/lib/*" tools/vision-agent/BusyProbe.java 90
 */
public class BusyProbe {
    public static void main(String[] args) throws Exception {
        long end = System.currentTimeMillis() + 1000L * (args.length > 0 ? Integer.parseInt(args[0]) : 90);
        String last = "";
        while (System.currentTimeMillis() < end) {
            var cursors = FormsAgentClient.getInstance().cursors();
            String now = cursors.isEmpty() ? "agent unavailable"
                    : cursors.get().isEmpty() ? "no answer from the Forms event thread" : String.join(", ", cursors.get());
            if (!now.equals(last)) System.out.println(LocalTime.now() + "  " + now);
            last = now;
            Thread.sleep(100);
        }
        System.exit(0);
    }
}
