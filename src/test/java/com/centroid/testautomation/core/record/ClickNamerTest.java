package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class ClickNamerTest {

    private static RecordedEvent click(String label, String locator) {
        return new RecordedEvent(1L, RecordedEvent.FORMS, "CLICK", "", "", label, "", locator);
    }

    @Test
    public void readsThePositionFromTheLocator() {
        assertArrayEquals(new int[] {95, 42}, ClickNamer.position("class:x.Y;x:95;y:42;via:listener"));
        assertNull(ClickNamer.position("class:x.Y"));
    }

    @Test
    public void onlyUnnamedPositionedFormsClicksNeedAName() {
        assertTrue(ClickNamer.needsName(click("", "class:a;x:1;y:2")));
        assertFalse(ClickNamer.needsName(click("Edit", "class:a;x:1;y:2")));
        assertFalse(ClickNamer.needsName(click("", "class:a")));
    }
}
