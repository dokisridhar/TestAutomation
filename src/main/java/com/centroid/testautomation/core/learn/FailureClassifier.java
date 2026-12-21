package com.centroid.testautomation.core.learn;

import java.util.Locale;

/**
 * Decides whether a failure could be fixed by something the framework can learn (and so deserves an
 * automatic rerun). Assertion failures and application errors are never learnable: the test must fail honestly.
 */
public final class FailureClassifier {

    public enum Kind { UNKNOWN_COMPONENT, LAUNCH_OR_ATTACH, LOCATOR, NOT_LEARNABLE }

    public record Result(Kind kind, String reason) {
        public boolean learnable() {
            return kind != Kind.NOT_LEARNABLE;
        }
    }

    private FailureClassifier() {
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
            if (msg.contains("unknown component") || msg.contains("kind=unknown")) {
                return new Result(Kind.UNKNOWN_COMPONENT, "agent reported an unmapped component");
            }
            if (msg.contains("inaccessibleobjectexception") || msg.contains("--add-opens")
                    || msg.contains("unsupportedclassversion") || msg.contains("attachnotsupported")
                    || msg.contains("agent did not respond") || msg.contains("agent handshake")) {
                return new Result(Kind.LAUNCH_OR_ATTACH, "client/agent launch or attach problem");
            }
            if (name.endsWith("NoSuchElementException") || name.endsWith("FormsElementNotFoundException")
                    || name.endsWith("MissingVisualAnchorException")) {
                return new Result(Kind.LOCATOR, "element or anchor not found");
            }
        }
        return new Result(Kind.NOT_LEARNABLE, "no learnable cause recognised");
    }
}
