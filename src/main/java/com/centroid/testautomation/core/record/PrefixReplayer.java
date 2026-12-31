package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.RecordRow;
import com.centroid.testautomation.core.forms.SelectLines;
import com.centroid.testautomation.core.CapturedValues;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.pages.forms.RecordedFormsFlow;
import com.centroid.testautomation.pages.web.RecordedWebFlow;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Before re-recording steps N to M, replays steps 1 to N-1 of the saved recording (browser and Forms applet) so the
 * application is exactly where step N starts. The steps are replayed the way a normal run replays them: the same
 * locators, the same keyboard-first Forms handling, secrets and captured values from configuration and earlier steps.
 * Nothing here records; the recorder is started by the caller once this returns.
 */
public final class PrefixReplayer {

    private static final Logger LOG = LoggerFactory.getLogger(PrefixReplayer.class);

    private PrefixReplayer() {
    }

    /** The actions of steps 1 to {@code from - 1}, prepared the way the feature generator prepares them. */
    static List<Action> prefix(List<RecordedEvent> events, Rerecord.Range range) {
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(events);
        if (range.from() > steps.size() + 1) {
            throw new IllegalArgumentException("The recording has " + steps.size() + " steps; there is no step " + range.from());
        }
        List<Action> head = steps.subList(0, Math.max(0, range.from() - 1)).stream().map(RecordingAnalyzer.Step::action).toList();
        return RecordingGenerator.menuShortcuts(RecordingGenerator.collapseLauncher(head));
    }

    /** The first step that cannot be replayed (a LOGIC step), or null. Checked before any browser opens. */
    static String firstUnreplayable(List<Action> actions) {
        for (Action a : actions) {
            if (a.type() == Action.Type.LOGIC) {
                return Rerecord.describe(a);
            }
        }
        return null;
    }

    /** @return how many actions were replayed */
    public static int replay(String slug, List<RecordedEvent> events, Rerecord.Range range, OafLoginPage login) {
        List<Action> actions = prefix(events, range);
        String blocked = firstUnreplayable(actions);
        if (blocked != null) {
            throw new IllegalStateException("Steps before step " + range.from() + " contain a step that cannot be replayed ('"
                    + blocked + "'). Re-record without replaying first and navigate by hand.");
        }
        if (actions.isEmpty()) {
            LOG.info("Re-record starts at step 1: nothing to replay first.");
            return 0;
        }
        LOG.info("REPLAYING {} step(s) before step {} so the application is where the new recording starts.", actions.size(),
                range.from());
        int n = play(slug, actions, login);
        LOG.info("REPLAY finished: the application is ready for step {}.", range.from());
        return n;
    }

    /**
     * Replays a whole saved recording (its setup is not included: expand it first with {@link RecordingRequires}).
     * Used to set up a session before recording or running a flow that starts in the middle of one.
     *
     * @return how many actions were replayed
     */
    public static int replayFlow(String slug, List<RecordedEvent> events, OafLoginPage login) {
        List<Action> actions = RecordingGenerator.menuShortcuts(RecordingGenerator.collapseLauncher(RecordingAnalyzer.analyze(events)));
        String blocked = firstUnreplayable(actions);
        if (blocked != null) {
            throw new IllegalStateException("The recording '" + slug + "' contains a step that cannot be replayed ('" + blocked
                    + "'), so it cannot be used as a setup.");
        }
        LOG.info("REPLAYING recording '{}' ({} step(s)) as setup.", slug, actions.size());
        int n = play(slug, actions, login);
        LOG.info("REPLAY of '{}' finished.", slug);
        return n;
    }

    /** Checks the whole recording can be replayed (no LOGIC step); null when it can, else the step text. */
    public static String firstUnreplayable(String slug, List<RecordedEvent> events) {
        return firstUnreplayable(RecordingGenerator.menuShortcuts(RecordingGenerator.collapseLauncher(RecordingAnalyzer.analyze(events))));
    }

    private static int play(String slug, List<Action> actions, OafLoginPage login) {
        RecordedWebFlow web = new ReplayWebFlow(actions);
        RecordedFormsFlow forms = actions.stream().anyMatch(Action::isForms) ? new ReplayFormsFlow() : null;
        int n = 0;
        for (Action a : actions) {
            n++;
            LOG.info("Replay {}/{}: {}", n, actions.size(), Rerecord.describe(a));
            try {
                run(slug, a, web, forms, login);
            } catch (RuntimeException e) {
                throw new IllegalStateException("Could not replay '" + Rerecord.describe(a) + "' (replayed step " + n + " of "
                        + actions.size() + "): " + e.getMessage() + "\nNothing was changed. Fix the cause, or re-record without "
                        + "replaying first and navigate by hand.", e);
            }
        }
        return n;
    }

    static void run(String slug, Action a, RecordedWebFlow web, RecordedFormsFlow forms, OafLoginPage login) {
        ConfigManager config = ConfigManager.getInstance();
        boolean f = a.isForms();
        switch (a.type()) {
            case LOGIN -> {
                login.login(config.getRequired("app.username"), config.getRequired("app.password"));
                if (!login.isHomePageDisplayed()) {
                    throw new IllegalStateException("the Home page was not displayed after login"
                            + login.loginErrorMessage().map(m -> " - login error: " + m).orElse(""));
                }
            }
            case SELECT -> {
                if (f) {
                    forms.select(a.window(), CapturedValues.resolve(a.label()));
                } else {
                    web.select(CapturedValues.resolve(a.label()));
                }
            }
            case ENTER -> {
                String secretKey = RecordingGenerator.secretKey(slug, a.label());
                if (f) {
                    if (a.secret()) {
                        forms.enterSecret(a.window(), a.label(), config.getRequired(secretKey));
                    } else {
                        forms.enter(a.window(), a.label(), CapturedValues.resolve(a.value()));
                    }
                } else if (a.secret()) {
                    web.enterSecret(a.label(), config.getRequired(secretKey));
                } else {
                    web.enter(a.label(), CapturedValues.resolve(a.value()));
                }
            }
            case CHOOSE -> {
                if (f) {
                    com.centroid.testautomation.core.forms.PopListChooser.choose(a.window(), a.label(), CapturedValues.resolve(a.value()));
                } else {
                    web.choose(a.label(), CapturedValues.resolve(a.value()));
                }
            }
            case PRESS -> {
                if (RecordingAnalyzer.CLEAR_FIELD_LABEL.equals(a.label())) {
                    ((com.centroid.testautomation.core.forms.BaseFormsPage) forms).clearField();
                } else {
                    forms.press(a.value());
                }
            }
            case OPEN_FORMS -> {
                if (forms == null) {
                    throw new IllegalStateException("a Forms window was expected but no Forms step is replayed");
                }
                forms.awaitLaunch();
            }
            case MENU -> forms.chooseMenu(a.label(), a.locator(), a.value());
            case TOOL, ENTRY -> com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressNamed(a.label());
            case TREE, CELL -> com.centroid.testautomation.core.forms.FormsAgentClient.getInstance()
                    .pressItem(a.type() == Action.Type.TREE, a.label(), a.value());
            case UNMATCHED -> {
                int[] at = RecordingGenerator.position(a);
                if (at == null) {
                    LOG.warn("Skipping a Forms click the recorder could not name or place: {}", a.locator());
                } else if (a.label().isBlank()) {
                    forms.clickAtPosition(at[0], at[1]);
                } else {
                    forms.clickAtPosition(a.label(), at[0], at[1]);
                }
            }
            case CAPTURE -> {
                if (f) {
                    forms.capture(a.window(), a.label(), a.value());
                } else {
                    web.capture(a.label(), a.value());
                }
            }
            case LOGIC -> throw new IllegalStateException("a logic step cannot be replayed");
            case GRID -> {
                switch (a.label()) {
                    case GridSteps.ALL -> SelectLines.all(a.window());
                    case GridSteps.TICK -> SelectLines.line(a.window(), Integer.parseInt(a.value()), true);
                    case GridSteps.UNTICK -> SelectLines.line(a.window(), Integer.parseInt(a.value()), false);
                    case GridSteps.NEW -> RecordRow.next(a.window(), a.value(), () -> forms.press("Down"), () -> forms.press("Tab"));
                    default -> RecordRow.clear();
                }
            }
        }
    }
}
