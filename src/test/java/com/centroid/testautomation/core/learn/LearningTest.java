package com.centroid.testautomation.core.learn;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

import com.centroid.testautomation.core.learn.LearnedEntry.State;

public class LearningTest {

    @TempDir Path tmp;

    @Test
    public void persistsAndReloads() throws Exception {
        Path f = tmp.toFile().toPath().resolve("p/learned.properties");
        LearningStore s = new LearningStore(f, "fp1");
        assertTrue(s.record("component", "oracle.apps.Foo", "FIELD;x", State.HEURISTIC));
        LearningStore again = new LearningStore(f, "fp1");
        assertEquals("FIELD;x", again.usable("component", "oracle.apps.Foo").orElseThrow());
        assertEquals(State.HEURISTIC, again.get("component", "oracle.apps.Foo").orElseThrow().state());
    }

    @Test
    public void confirmedIsNeverOverwrittenByHeuristic() {
        LearningStore s = new LearningStore(tmp.toFile().toPath().resolve("a"), "fp");
        s.record("c", "k", "FIELD", State.HEURISTIC);
        s.confirm("c", "k");
        assertFalse(s.record("c", "k", "BUTTON", State.HEURISTIC));
        assertEquals("FIELD", s.usable("c", "k").orElseThrow());
        assertEquals(State.CONFIRMED, s.get("c", "k").orElseThrow().state());
    }

    @Test
    public void sameHeuristicValueDoesNotCountAsChange() {
        LearningStore s = new LearningStore(tmp.toFile().toPath().resolve("b"), "fp");
        assertTrue(s.record("c", "k", "FIELD", State.HEURISTIC));
        assertFalse(s.record("c", "k", "FIELD", State.HEURISTIC));
        assertEquals(2, s.get("c", "k").orElseThrow().hits());
    }

    @Test
    public void suspectIsNotUsableButCanBeReplaced() {
        LearningStore s = new LearningStore(tmp.toFile().toPath().resolve("c"), "fp");
        s.record("c", "k", "FIELD", State.HEURISTIC);
        s.markSuspect("c", "k");
        assertTrue(s.usable("c", "k").isEmpty());
        assertTrue(s.record("c", "k", "LIST", State.HEURISTIC));
        assertEquals("LIST", s.usable("c", "k").orElseThrow());
    }

    @Test
    public void otherFingerprintIsSetAsideNotDeleted() {
        Path f = tmp.toFile().toPath().resolve("d");
        new LearningStore(f, "old").record("c", "k", "FIELD", State.CONFIRMED);
        LearningStore fresh = new LearningStore(f, "new");
        assertTrue(fresh.usable("c", "k").isEmpty());
        assertEquals(1, fresh.size());
        assertTrue(new LearningStore(f, "old").usable("c", "k").isPresent());
    }

    @Test
    public void valueMayContainSemicolonsAndCorruptLinesAreSkipped() throws Exception {
        Path f = tmp.toFile().toPath().resolve("e");
        new LearningStore(f, "fp").record("c", "k", "a;b;c", State.CONFIRMED);
        Files.writeString(f, Files.readString(f) + "garbage=nope\n");
        assertEquals("a;b;c", new LearningStore(f, "fp").usable("c", "k").orElseThrow());
    }

    @Test
    public void classifierSeparatesLearnableFromHonestFailures() {
        assertFalse(FailureClassifier.classify(new AssertionError("x")).learnable());
        assertEquals(FailureClassifier.Kind.LAUNCH_OR_ATTACH,
                FailureClassifier.classify(new RuntimeException("wrap",
                        new IllegalStateException("InaccessibleObjectException: --add-opens"))).kind());
        assertEquals(FailureClassifier.Kind.UNKNOWN_COMPONENT,
                FailureClassifier.classify(new RuntimeException("Unknown component class Foo")).kind());
        assertFalse(FailureClassifier.classify(new RuntimeException("boom")).learnable());
    }

    @Test
    public void retryPolicyIsBounded() {
        RetryPolicy p = new RetryPolicy();
        assertFalse(p.shouldRetry(false, "a"));
        assertFalse(p.shouldRetry(true, null));
        assertTrue(p.shouldRetry(true, "a"));
        assertFalse(p.shouldRetry(true, "a"));
        assertTrue(p.shouldRetry(true, "b"));
        assertFalse(p.shouldRetry(true, "c"));
        assertEquals(3, p.attempts());
    }

    @Test
    public void guesserUsesRoleThenClassName() {
        assertEquals("FIELD", ComponentKindGuesser.guess("text", "x.Y").orElseThrow());
        assertEquals("BUTTON", ComponentKindGuesser.guess(null, "oracle.forms.ui.VButton").orElseThrow());
        assertTrue(ComponentKindGuesser.guess("", "x.Mystery").isEmpty());
    }
}
