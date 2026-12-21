package com.centroid.testautomation.core.learn;

import java.util.Locale;

/**
 * Decides whether a failure could be fixed by something the framework can learn (and so deserves an
 * automatic rerun). Assertion failures and application errors are never learnable: the test must fail honestly.
 */
public final class FailureClassifier {

    /**
     * {@code INTERMITTENT}: the environment hiccuped (network, closed browser, slow navigation); the same run may pass
     * when repeated. {@code MISSING_INPUT}: a step needed a value an earlier scenario should have captured; fix or rerun
     * that earlier scenario first. {@code NOT_LEARNABLE}: a real failure; a plain rerun will fail the same way.
     */
    public enum Kind { UNKNOWN_COMPONENT, LAUNCH_OR_ATTACH, LOCATOR, INTERMITTENT, MISSING_INPUT, NOT_LEARNABLE }

    public record Result(Kind kind, String reason) {
        public boolean learnable() {
            return isLearnable(kind);
        }
    }

    private FailureClassifier() {
    }

    /** Kinds the framework can fix by learning something, which makes an automatic rerun worthwhile. */
    public static boolean isLearnable(Kind kind) {
        return kind == Kind.UNKNOWN_COMPONENT || kind == Kind.LAUNCH_OR_ATTACH || kind == Kind.LOCATOR;
    }

    /** Kinds where repeating the same scenario unchanged has a fair chance to pass. */
    public static boolean isRetryable(Kind kind) {
        return kind == Kind.INTERMITTENT || kind == Kind.LAUNCH_OR_ATTACH;
    }

    public static Result classify(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String name = t.getClass().getName();
            String msg = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
            if (t instanceof AssertionError || name.endsWith("ComparisonFailure")) {
                return new Result(Kind.NOT_LEARNABLE, "assertion failure");
            }
            if (name.endsWith("FormsApplicationErrorException")) {
                return new Result(Kind.NOT_LEARNABLE, "application error shown by Forms");
            }
            if (msg.contains("no captured value for")) {
                return new Result(Kind.MISSING_INPUT, "a value from an earlier step or scenario was never captured");
            }
            if (msg.contains("net::err_") || msg.contains("connection reset") || msg.contains("connection refused")
                    || msg.contains("target closed") || msg.contains("browser has been closed")
                    || msg.contains("has been closed") || msg.contains("sockettimeout") || msg.contains("read timed out")
                    || msg.contains("navigating to") || msg.contains("502 bad gateway") || msg.contains("503 service")) {
                return new Result(Kind.INTERMITTENT, "environment or network hiccup");
            }
            if (msg.contains("unknown component") || msg.contains("kind=unknown")) {
                return new Result(Kind.UNKNOWN_COMPONENT, "agent reported an unmapped component");
            }
            if (msg.contains("inaccessibleobjectexception") || msg.contains("--add-opens")
                    || msg.contains("unsupportedclassversion") || msg.contains("attachnotsupported")
                    || msg.contains("agent did not respond") || msg.contains("agent handshake")) {
                return new Result(Kind.LAUNCH_OR_ATTACH, "client/agent launch or attach problem");
            }
            if (name.endsWith("playwright.TimeoutError") && msg.contains("locator(")
                    || name.endsWith("NoSuchElementException") || name.endsWith("FormsElementNotFoundException")
                    || name.endsWith("MissingVisualAnchorException")) {
                return new Result(Kind.LOCATOR, "element or anchor not found");
            }
        }
        return new Result(Kind.NOT_LEARNABLE, "no learnable cause recognised");
    }
}
