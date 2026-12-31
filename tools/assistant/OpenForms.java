import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsLaunchMode;
import com.centroid.testautomation.core.forms.JnlpLauncher;
import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.pages.forms.ebs.JavaSecurityDialogHandler;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.options.WaitForSelectorState;
import com.sun.tools.attach.VirtualMachine;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.event.InputEvent;
import java.awt.image.BufferedImage;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.List;

/**
 * Opens a new Oracle Forms client from nothing: browser, EBS login, responsibility, menu function, Java security
 * prompt. Sign-in is the framework's own Playwright page; the menu is clicked here, visible links only. The browser
 * is left running with a debugging port, so the next call reuses its sign-in. Prints "FORMS_PID n" when the Forms
 * window is ready.
 *
 * <p>Run from the project root after "mvn compile":
 * java -cp "target/classes:src/test/resources:target/lib/*" tools/assistant/OpenForms.java [--responsibility name] [--menu "A > B" | --function name]
 * The address and sign-in come from the usual configuration (APP_EBS_BASE_URL, APP_EBS_USERNAME, APP_EBS_PASSWORD,
 * or config.local.properties).
 */
public class OpenForms {
    static final int BROWSER_PORT = 9333;
    static final Path PROFILE = Path.of(".ta-profile/forms-browser").toAbsolutePath();

    static final String PROMPT_SYSTEM = "You find Java security prompts in a screenshot of a computer screen.";

    public static void main(String[] args) {
        Store.migrate();
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, java.nio.charset.StandardCharsets.UTF_8));
        String responsibility = "", menu = "", function = "";
        try { // what was last chosen on the web page, when the command does not say
            var saved = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(java.nio.file.Path.of(".ta-profile/assistant-settings.json"))).getAsJsonObject();
            responsibility = Assistant.str(saved, "responsibility");
            menu = Assistant.str(saved, "menu");
        } catch (java.io.IOException none) { // nothing was saved: the command has to say
        }
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (args[i].equals("--responsibility")) responsibility = args[i + 1];
            else if (args[i].equals("--menu")) menu = args[i + 1];
            else if (args[i].equals("--function")) function = args[i + 1];
            else if (args[i].equals("--model")) Assistant.model = args[i + 1];
        }
        if (responsibility.isBlank() || menu.isBlank() && function.isBlank()) {
            System.out.println("STOPPED: could not open Forms: give --responsibility, and --menu or --function");
            System.exit(1);
        }
        configure();
        stopOnRequest();
        try {
            open(responsibility, menu, function);
            System.exit(0);
        } catch (Exception e) {
            System.out.println("STOPPED: could not open Forms: " + e.getMessage());
            System.exit(1);
        }
    }

    /** What the program that started this one sends, other than "stop": answers to questions. */
    static final java.util.concurrent.BlockingQueue<String> answers = new java.util.concurrent.LinkedBlockingQueue<>();

    static void stopOnRequest() {
        Thread reader = new Thread(() -> new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).lines().forEach(line -> {
            if (line.equals("stop")) {
                System.out.println("Stopped by the user.");
                System.exit(2);
            }
            answers.offer(line);
        }));
        reader.setDaemon(true);
        reader.start();
    }

    /** A menu path says what to click; without one, a link is found for the function that is to be opened. */
    static void open(String responsibility, String menu, String function) throws Exception {
        signIn(responsibility);
        if (menu.isBlank()) menu = menuFor(responsibility, function);
        Set<String> before = clients();
        Instant since = Instant.now();
        System.out.println("Menu: " + menu);
        FormsLaunchMode.use(FormsLaunchMode.current());
        DriverManager.purgeJnlpDownloads();
        clickMenu(responsibility, menu);
        waitForForms(before, since);
    }

    /** The menu paths of the responsibility's Forms links, those in closed folders too: the page holds them all. */
    static final String FORMS_LINKS = """
            item => [...item.querySelectorAll('a[href^="javascript:launchForm"]')].map(link => {
                const path = [link.textContent.trim()];
                for (let at = link.closest('li').parentElement.closest('li'); at && at !== item;
                        at = at.parentElement.closest('li')) path.unshift(at.querySelector(':scope > a').textContent.trim());
                return path.join(' > ');
            })""";

    /**
     * The Forms link of the function's name, for when no menu path is given. With none of that name this stops: no
     * other form is opened in its place.
     */
    static String menuFor(String responsibility, String function) {
        responsibility = linkName(DriverManager.getPage().locator("a"), responsibility, "responsibility");
        Locator name = DriverManager.getPage().locator("xpath=//li/a[normalize-space(.)=" + OafLoginPage.xpathLiteral(responsibility) + "]");
        name.first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.ATTACHED));
        List<?> found = (List<?>) name.first().locator("xpath=..").evaluate(FORMS_LINKS);
        List<String> paths = found.stream().map(String::valueOf).toList();
        String[] levels = function.split(Names.LEVELS);
        String wanted = levels[levels.length - 1].trim();
        var same = Names.match(wanted, paths.stream().map(OpenForms::last).toList());
        if (same.isPresent()) return paths.stream().filter(p -> last(p).equals(same.get())).findFirst().orElseThrow();
        throw new IllegalStateException("no Forms link called \"" + wanted + "\" is under " + responsibility
                + " on the Home Page. Give the menu path (Folder > Function), or open Forms yourself and run again");
    }

    static String last(String path) {
        return path.substring(path.lastIndexOf('>') + 1).trim();
    }

    /**
     * Clicks a menu path such as "Folder > Function" under the responsibility. Only links that are shown are used:
     * a function inside a closed folder is reached by naming that folder in the path. The framework's launchFunction
     * takes the first link of the name in the page, which can be a hidden one in another folder.
     */
    static void clickMenu(String responsibility, String menu) {
        clickMenu(DriverManager.getPage(), responsibility, menu);
    }

    static void clickMenu(Page page, String responsibility, String menu) {
        responsibility = linkName(page.locator("a"), responsibility, "responsibility");
        List<String> names = new ArrayList<>(Arrays.stream(menu.split(Names.LEVELS)).map(String::trim).filter(s -> !s.isEmpty()).toList());
        if (names.isEmpty()) throw new IllegalArgumentException("the menu path is empty");
        Locator top = shown(page.locator("xpath=//a[normalize-space(.)=" + OafLoginPage.xpathLiteral(responsibility) + "]"));
        // The responsibility link is a toggle: signing in can have closed a menu that was already open.
        // Its entries show it is open, however the first name was typed.
        if (!appears(below(top, names.get(0)).or(entries(top)).first(), 5)) top.click();
        Locator at = top;
        for (int i = 0; i < names.size(); i++) {
            Locator link = below(at, names.get(i));
            if (!appears(link, 5)) {
                String real = linkName(at.locator("xpath=following::a"), names.get(i), "menu link");
                names.set(i, real);
                link = below(at, real);
            }
            if (!appears(link, 10))
                throw new IllegalStateException("no visible menu link '" + names.get(i) + "' in '" + menu + "'. If it is inside "
                        + "a closed folder, put the folder in the menu path: Folder > " + names.get(i));
            // A folder that is already open is not clicked, as that would close it.
            if (i == names.size() - 1 || !below(link, names.get(i + 1)).isVisible() && !entries(link).isVisible()) {
                System.out.println("Clicking menu link: " + names.get(i));
                link.click();
            }
            at = link;
        }
    }

    /**
     * The text of the shown link that is meant: the name itself, or the only one a typo away. Otherwise the name is
     * kept, the closest are printed, and the click that follows fails as it would have.
     */
    static String linkName(Locator links, String wanted, String what) {
        if (appears(shown(links.page().locator("xpath=//a[normalize-space(.)=" + OafLoginPage.xpathLiteral(wanted) + "]")), 3))
            return wanted;
        List<String> offered = links.filter(new Locator.FilterOptions().setVisible(true)).allInnerTexts().stream()
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        var found = Names.match(wanted, offered);
        if (found.isPresent()) System.out.println("Corrected " + what + " \"" + wanted + "\" to \"" + found.get() + "\"");
        else System.out.println("No " + what + " called \"" + wanted + "\". The closest: " + String.join("; ", Names.closest(wanted, offered, 5)));
        return found.orElse(wanted);
    }

    static Locator shown(Locator links) {
        return links.filter(new Locator.FilterOptions().setVisible(true)).first();
    }

    /** The first shown link inside this link's own menu. */
    static Locator entries(Locator link) {
        return shown(link.locator("xpath=..//li/a"));
    }

    /** The first shown link of this name after the given one. */
    static Locator below(Locator from, String name) {
        return shown(from.locator("xpath=following::a[normalize-space(.)=" + OafLoginPage.xpathLiteral(name) + "]"));
    }

    static boolean appears(Locator link, int seconds) {
        try {
            link.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(seconds * 1000.0));
            return true;
        } catch (TimeoutError e) {
            return false;
        }
    }

    /** Signs in, or takes over the browser's sign-in, and expands the responsibility. WebTask.java uses this too. */
    static OafLoginPage signIn(String responsibility) throws Exception {
        ConfigManager config = ConfigManager.getInstance();
        String user = config.getRequired("app.username"), password = config.getRequired("app.password");
        startBrowser(config);
        DriverManager.getPage(); // attaches now, so that the login page can find an existing signed-in tab
        OafLoginPage web = new OafLoginPage();
        System.out.println("Opening " + config.getRequired("app.base.url"));
        web.openLoginPage(); // goes straight to the Home Page when the browser is still signed in
        web.login(user, password);
        if (!web.isHomePageDisplayed())
            throw new IllegalStateException("the Home Page did not appear" + web.loginErrorMessage().map(m -> ": " + m).orElse(""));
        SignedIn.read(DriverManager.getPage());
        responsibility = linkName(DriverManager.getPage().locator("a"), responsibility, "responsibility");
        System.out.println("Signed in. Responsibility: " + responsibility);
        web.selectResponsibility(responsibility);
        return web;
    }

    /** Logs out of the web pages in the browser this program signed in with; the browser stays open. */
    static void logOut(java.util.function.Consumer<String> say) throws Exception {
        if (!browserRunning()) {
            say.accept("No signed-in browser is open, so there is nothing to log out of");
            return;
        }
        configure();
        DriverManager.getPage();
        OafLoginPage web = new OafLoginPage();
        web.openLoginPage(); // the Home page when still signed in, else the login page
        if (web.isHomePageDisplayed()) {
            web.logout();
            if (!web.isLoggedOut()) throw new IllegalStateException("the login page did not appear after Logout");
        }
        say.accept("Logged out");
    }

    /** The settings every program that signs in needs. */
    static void configure() {
        System.setProperty("app.id", "ebs");
        System.setProperty("reuse.oaf.session", "true");
        System.setProperty("reuse.oaf.debugger.address", "localhost:" + BROWSER_PORT);
        System.setProperty("reuse.forms.session", "false"); // reusing an open client is chosen on the page, not here
    }

    /** Waits for the new client's window, accepting the Java prompts that only some launches show. */
    static void waitForForms(Set<String> before, Instant since) throws Exception {
        JavaSecurityDialogHandler prompts = null;
        try {
            prompts = new JavaSecurityDialogHandler();
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Cannot watch for Java prompts (" + e.getMessage() + "). If one appears, accept it yourself.");
        }
        FormsAgentClient agent = FormsAgentClient.getInstance();
        boolean launched = false;
        long look = System.currentTimeMillis() + 1000L * ConfigManager.getInstance().getInt("assistant.prompt.after.seconds", 20);
        int looks = 0;
        long end = System.currentTimeMillis() + Duration.ofSeconds(ConfigManager.getInstance().getInt("forms.timeout.seconds", 120)).toMillis();
        System.out.println("Waiting for the Forms window");
        while (System.currentTimeMillis() < end) {
            DriverManager.getPage().waitForTimeout(1000); // Playwright delivers downloads only while it is called
            Set<String> added = clients();
            added.removeAll(before);
            if (added.isEmpty()) {
                // The downloaded launcher file is waiting to be started.
                var jnlp = DriverManager.pollJnlpDownload(since);
                if (!launched && jnlp.isPresent()) {
                    JnlpLauncher.launch(jnlp.get());
                    launched = true;
                }
            } else {
                String pid = added.stream().max(Comparator.comparingLong(Long::parseLong)).get();
                System.setProperty("forms.agent.pid", pid);
                var windows = agent.snapshot().map(s -> s.windows()).orElse(List.of());
                if (windows.stream().anyMatch(w -> !w.equals("Forms main frame")) && windows.contains("Forms main frame")) {
                    System.out.println("Forms is open: " + String.join(", ", windows));
                    SignedIn.remember(pid);
                    System.out.println("FORMS_PID " + pid);
                    return;
                }
            }
            if (prompts != null) {
                try {
                    prompts.handleIfPresent(new org.sikuli.script.Screen());
                } catch (RuntimeException | LinkageError e) {
                    System.out.println("Cannot watch for Java prompts (" + e.getMessage() + "). If one appears, accept it yourself.");
                    prompts = null;
                }
            }
            // Still no Forms window: a prompt the stored images do not match may be on screen.
            if (System.currentTimeMillis() > look && looks < 5) {
                looks = answerPrompt() ? looks + 1 : looks + 2;
                look = System.currentTimeMillis() + 15_000;
            }
        }
        throw new IllegalStateException("the Forms window did not appear. Look for a Java prompt or error on screen.");
    }

    /** What to click on a Java prompt, in the image's 0-1000 coordinates. */
    record Prompt(String says, String button, Point accept, Point press) {}

    /** The model's reading of the screen; null when it sees no Java prompt with a Continue or Run button. */
    static Prompt prompt(BufferedImage screen) throws Exception {
        var r = Assistant.json(Assistant.chat(PROMPT_SYSTEM,
                "Is a Java or Java Web Start security prompt open (a warning about a certificate, a connection or running an application)? "
                        + "Reply with ONLY JSON {\"prompt\":true or false,\"says\":\"its title and first sentence\","
                        + "\"button\":\"the label of the button that lets it go on\",\"box\":[ymin,xmin,ymax,xmax] of that button,"
                        + "\"checkbox\":[ymin,xmin,ymax,xmax] of an unticked box that must be ticked first, else []}. "
                        + "Coordinates are 0-1000.", screen, true));
        String button = Assistant.str(r, "button").strip();
        Point press = centre(r.get("box"));
        // Nothing else is ever clicked: not an update, an install, a password box or another program's dialog.
        if (!Assistant.str(r, "prompt").equals("true") || !button.matches("(?i)continue|run") || press == null) return null;
        return new Prompt(Assistant.str(r, "says"), button, centre(r.get("checkbox")), press);
    }

    static Point centre(com.google.gson.JsonElement box) {
        if (box == null || !box.isJsonArray() || box.getAsJsonArray().size() != 4) return null;
        var b = box.getAsJsonArray();
        return new Point((b.get(1).getAsInt() + b.get(3).getAsInt()) / 2, (b.get(0).getAsInt() + b.get(2).getAsInt()) / 2);
    }

    /** False when the model could not be asked, so that it is asked less often. */
    static boolean answerPrompt() {
        try {
            Robot robot = new Robot();
            Rectangle all = new Rectangle(java.awt.Toolkit.getDefaultToolkit().getScreenSize());
            System.out.println("No Forms window yet. The model is looking for a Java prompt");
            Prompt found = prompt(robot.createScreenCapture(all));
            if (found == null) return true;
            System.out.println("Java prompt: " + found.says() + " -> clicking " + found.button() + " (found by vision)");
            if (found.accept() != null) click(robot, all, found.accept());
            click(robot, all, found.press());
            return true;
        } catch (Exception e) {
            System.out.println("The model could not look at the screen: " + e.getMessage());
            return false;
        }
    }

    static void click(Robot robot, Rectangle screen, Point at) {
        robot.mouseMove(screen.x + at.x * screen.width / 1000, screen.y + at.y * screen.height / 1000);
        robot.delay(150);
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.delay(60);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        robot.delay(500);
    }

    /** Process ids of the open Forms clients. */
    static Set<String> clients() {
        List<String> patterns = ConfigManager.getInstance().getList("forms.agent.vm.patterns");
        Set<String> pids = new HashSet<>();
        VirtualMachine.list().forEach(vm -> {
            if (patterns.stream().anyMatch(vm.displayName()::contains)) pids.add(vm.id());
        });
        return pids;
    }

    static boolean browserRunning() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("localhost", BROWSER_PORT), 500);
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** Where the browser is installed: the usual macOS place, or the first of the usual Windows ones that has it. */
    static Path browserProgram(String app) {
        if (!WindowFront.WINDOWS) return Path.of("/Applications/" + app + ".app/Contents/MacOS/" + app);
        String below = app.equals("Microsoft Edge") ? "Microsoft\\Edge\\Application\\msedge.exe" : "Google\\Chrome\\Application\\chrome.exe";
        for (String root : new String[] {"ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"}) {
            String folder = System.getenv(root);
            if (folder != null && Files.isExecutable(Path.of(folder, below))) return Path.of(folder, below);
        }
        return Path.of(below); // not found: reported as not installed
    }

    /** A browser of its own that outlives this program, which keeps the EBS sign-in for the next time. */
    static void startBrowser(ConfigManager config) throws Exception {
        if (browserRunning()) return;
        String app = config.get("browser", "chrome").equalsIgnoreCase("edge") ? "Microsoft Edge" : "Google Chrome";
        Path binary = browserProgram(app);
        if (!Files.isExecutable(binary)) throw new IllegalStateException(app + " is not installed");
        Path preferences = PROFILE.resolve("Default/Preferences");
        if (!Files.exists(preferences)) { // lets the launcher file and the jnlps link through without a prompt
            Files.createDirectories(preferences.getParent());
            Files.writeString(preferences, DriverManager.preferencesJson(DriverManager.downloadDirectory()));
        }
        List<String> command = new ArrayList<>(List.of(binary.toString(), "--remote-debugging-port=" + BROWSER_PORT,
                "--user-data-dir=" + PROFILE, "--no-first-run", "--no-default-browser-check",
                "--safebrowsing-disable-download-protection", "--disable-features=DownloadBubble,DownloadBubbleV2,InsecureDownloadWarnings"));
        if (config.getBoolean("browser.accept.insecure.certs", true)) command.add("--ignore-certificate-errors");
        System.out.println("Starting " + app);
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        for (int i = 0; i < 40 && !browserRunning(); i++) Thread.sleep(500);
        if (!browserRunning()) throw new IllegalStateException(app + " did not start");
    }
}
