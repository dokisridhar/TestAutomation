package com.centroid.testautomation.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Finds typing steps that no Tab follows while auto Tab is off. The GUI applies the same rule in index.html. */
public final class TabSteps {

    private static final String KEYWORD = "^(?:(?:Given|When|Then|And|But|\\*)\\s+)?";
    private static final Pattern WEB_TYPING = Pattern.compile(KEYWORD + "the user enters \"[^\"]*\" in the \"[^\"]*\" field$");
    private static final Pattern FORMS_TYPING =
            Pattern.compile(KEYWORD + "in Forms the user enters \"[^\"]*\" in the \"[^\"]*\" field of \"[^\"]*\"$");
    private static final Pattern TAB = Pattern.compile(KEYWORD + "(?:in Forms )?the user presses \"(?:Shift\\+)?Tab\"$");

    private TabSteps() {
    }

    /** 1-based numbers of the typing steps with auto Tab off for their tier and no Tab step right after them. */
    public static List<Integer> missing(List<String> steps, boolean webAutoTab, boolean formsAutoTab) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            String step = steps.get(i).strip();
            boolean needs = !webAutoTab && WEB_TYPING.matcher(step).matches()
                    || !formsAutoTab && FORMS_TYPING.matcher(step).matches();
            if (needs && (i + 1 >= steps.size() || !TAB.matcher(steps.get(i + 1).strip()).matches())) {
                out.add(i + 1);
            }
        }
        return out;
    }
}
