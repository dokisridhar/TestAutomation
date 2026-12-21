package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FormsAgentAttachReplyTest {

    @Test
    public void java8SuccessReplyIsRecognised() {
        assertTrue(FormsAgentClient.isJava8SuccessReply("0"));
        assertTrue(FormsAgentClient.isJava8SuccessReply("Failed to load agent library: 0"));
    }

    @Test
    public void realFailuresAreNotIgnored() {
        assertFalse(FormsAgentClient.isJava8SuccessReply(null));
        assertFalse(FormsAgentClient.isJava8SuccessReply("Failed to load agent library: 100"));
        assertFalse(FormsAgentClient.isJava8SuccessReply("Agent JAR not found"));
    }
}
