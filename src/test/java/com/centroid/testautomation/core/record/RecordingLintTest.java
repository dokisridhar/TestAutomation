package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

public class RecordingLintTest {

    private static Action click(String label) {
        return new Action(Action.Type.SELECT, "FORMS", "Win", label, "", "", false);
    }

    private static Action tab() {
        return new Action(Action.Type.PRESS, "FORMS", "Win", "", "Tab", "", false);
    }

    @Test
    void flagsDuplicateBadLabelTabRunAndFixedDate() {
        var issues = RecordingLint.check(List.of(click("Action"), click("Action"), click("ar"), tab(), tab(), tab(), tab(),
                new Action(Action.Type.ENTER, "FORMS", "Win", "Need-By", "23-dec-2026", "", false)));
        assertTrue(issues.stream().anyMatch(i -> i.code().equals("DUPLICATE") && i.from() == 2 && i.fix().equals("delete")));
        assertTrue(issues.stream().anyMatch(i -> i.code().equals("BAD_LABEL") && i.from() == 3));
        assertTrue(issues.stream().anyMatch(i -> i.code().equals("TAB_RUN") && i.from() == 4 && i.to() == 7));
        assertTrue(issues.stream().anyMatch(i -> i.code().equals("FIXED_DATE") && i.from() == 8));
    }

    @Test
    void cleanRecordingHasNoIssues() {
        assertEquals(0, RecordingLint.check(List.of(click("Approve... alt A"), click("Find alt i"))).size());
    }

    @Test
    void itoCreateStyleNamesAreSuspicious() {
        assertTrue(RecordingLint.suspiciousLabel("itoCreate"));
        assertTrue(!RecordingLint.suspiciousLabel("Approve... alt A"));
    }
}
