package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Only the agent's one class is packaged into the Forms client: a nested or anonymous class would be missing there. */
class FormsAgentPackagingTest {

    @Test
    void theAgentIsASingleClass() {
        File folder = new File("target/classes/forms-agent-bytecode/com/centroid/testautomation/agent");
        assertEquals(List.of("FormsAgent.class"), List.of(folder.list()));
    }
}
