package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FormsRecordRestartTest {

    @Test
    public void restartsWhenTheFormsJvmChangesWhileRecording() {
        assertTrue(FormsAgentClient.needsRecordRestart(95694, 95715));
    }

    @Test
    public void doesNotRestartOnTheSameJvmOrWhenNotRecording() {
        assertFalse(FormsAgentClient.needsRecordRestart(95694, 95694));
        assertFalse(FormsAgentClient.needsRecordRestart(-1, 95715));
    }
}
