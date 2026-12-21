package com.centroid.testautomation.core.record;

/**
 * A meaningful step derived from raw events (typed characters merged, focus clicks dropped, login collapsed).
 *
 * @param secret true when the value is a secret: it is never stored, the generated step reads it from configuration
 */
public record Action(Type type, String source, String window, String label, String value, String locator, boolean secret) {

    public enum Type { LOGIN, SELECT, ENTER, CHOOSE, PRESS, OPEN_FORMS, UNMATCHED, MENU }

    public boolean isForms() {
        return RecordedEvent.FORMS.equals(source);
    }
}
