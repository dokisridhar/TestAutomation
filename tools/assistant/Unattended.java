import com.sun.jna.Native;
import com.sun.jna.win32.StdCallLibrary;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/**
 * The Windows form of run-unattended.sh (see there for the options and exit codes); run-unattended.cmd starts it.
 * java -cp "target/classes;src/test/resources;target/lib/*" tools/assistant/Unattended.java forms|web ... file
 */
public class Unattended {
    interface Awake extends StdCallLibrary { int SetThreadExecutionState(int flags); }

    static void usage() {
        System.err.println("run-unattended forms [--pid N | --responsibility NAME --menu \"A > B\" | --function NAME] [--model M]\n"
                + "                     [--yes-save] [--no-save] [--no-approve] [--dry-run] [--plan] <task file>\n"
                + "run-unattended web   [--model M] <plan.json>");
        System.exit(64);
    }

    static void notReady(String why) {
        System.err.println("NOT READY: " + why);
        System.exit(4);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || !args[0].matches("forms|web")) usage();
        String pid = "", model = "", file = "";
        List<String> open = new ArrayList<>(), flags = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--pid", "--responsibility", "--menu", "--function", "--model" -> {
                    if (i + 1 >= args.length) usage();
                    String option = args[i], value = args[++i];
                    if (option.equals("--pid")) pid = value;
                    else if (option.equals("--model")) model = value;
                    else open.addAll(List.of(option, value));
                }
                case "--yes-save", "--no-save", "--no-approve", "--dry-run", "--plan" -> flags.add(args[i]);
                default -> {
                    if (args[i].startsWith("-") || !file.isEmpty()) usage();
                    file = args[i];
                }
            }
        }
        if (file.isEmpty()) usage();
        String from = System.getenv("START_DIR"); // where the person was: the script moves to the project
        Path task = (from == null ? Path.of("") : Path.of(from)).resolve(file).toAbsolutePath();
        if (!Files.isReadable(task)) notReady("cannot read " + task);
        List<String> model_ = model.isEmpty() ? List.of() : List.of("--model", model);
        if (WindowFront.WINDOWS) {
            if (output("tasklist", "/fi", "imagename eq LogonUI.exe").contains("LogonUI.exe")) notReady("the screen is locked");
            // One job at a time: they share the mouse, the keyboard and the browser.
            if (output("powershell", "-NoProfile", "-Command", "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | ForEach-Object CommandLine")
                    .matches("(?s).*(HybridAgent|WebTask|OpenForms)\\.java.*")) notReady("another run is going");
            // No sleep while this runs (ES_CONTINUOUS | ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED).
            Native.load("kernel32", Awake.class).SetThreadExecutionState(0x80000003);
        }

        if (args[0].equals("web")) {
            // A model is only asked when a step fails, so it is not required here.
            System.exit(run("WebTask.java", model_, List.of(task.toString()), null));
        }
        try {
            HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:11434/api/tags")).timeout(Duration.ofSeconds(5)).build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            notReady("Ollama is not answering on localhost:11434");
        }
        if (pid.isEmpty()) {
            String[] opened = { "" };
            run("OpenForms.java", open, model_, opened);
            pid = opened[0];
            if (pid.isEmpty()) {
                System.err.println("Forms did not open. Nothing was run.");
                System.exit(1);
            }
        }
        List<String> rest = new ArrayList<>(model_);
        rest.addAll(flags);
        rest.add(task.toString());
        System.exit(run("HybridAgent.java", List.of("--pid", pid, "--unattended"), rest, null));
    }

    /** Runs one of the programs beside this one; formsPid, when given, receives the id from its FORMS_PID line. */
    static int run(String program, List<String> first, List<String> rest, String[] formsPid) throws Exception {
        List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElse("java"),
                "-cp", System.getProperty("java.class.path"), "tools/assistant/" + program));
        command.addAll(first);
        command.addAll(rest);
        ProcessBuilder b = new ProcessBuilder(command).redirectErrorStream(true);
        if (formsPid == null) b.redirectOutput(ProcessBuilder.Redirect.INHERIT);
        Process p = b.start();
        p.getOutputStream().close(); // nobody to answer
        if (formsPid != null) {
            try (BufferedReader lines = p.inputReader()) {
                for (String line; (line = lines.readLine()) != null; ) {
                    System.out.println(line);
                    if (line.startsWith("FORMS_PID ")) formsPid[0] = line.substring(10).trim();
                }
            }
        }
        return p.waitFor();
    }

    static String output(String... command) throws Exception {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String text = new String(p.getInputStream().readAllBytes(), Charset.defaultCharset());
        p.waitFor();
        return text;
    }
}
