package com.centroid.testautomation.core.forms;

import java.util.Optional;

import com.centroid.testautomation.core.learn.ComponentKindGuesser;
import com.centroid.testautomation.core.learn.Learned;
import com.centroid.testautomation.core.learn.LearnedEntry.State;

/**
 * Resolves components the agent could not classify (kind {@code UNKNOWN}). It uses learned knowledge first, then
 * a guess from the accessible role and class name, which it records as {@code heuristic}. The mapping only
 * changes how elements are found and read, never what a test asserts.
 */
public final class ComponentMapper {

    private ComponentMapper() {
    }

    public static FormsSnapshot resolve(FormsSnapshot raw) {
        return raw.map(ComponentMapper::resolve);
    }

    static FormsSnapshot.Element resolve(FormsSnapshot.Element e) {
        if (!"UNKNOWN".equals(e.kind())) {
            return e;
        }
        Optional<String> learned = Learned.known(Learned.CAT_COMPONENT, e.type());
        if (learned.isPresent()) {
            return e.withKind(learned.get());
        }
        Optional<String> guess = ComponentKindGuesser.guess(e.role(), e.type());
        if (guess.isEmpty()) {
            return e;
        }
        Learned.learn(Learned.CAT_COMPONENT, e.type(), guess.get(), State.HEURISTIC);
        return e.withKind(guess.get());
    }
}
