package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.forms.FormsRecorder;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Notices a poplist pick while recording. The open dropdown is invisible to the Forms agent, so a pick shows up only as
 * a click on the list followed by a second click (on the item). After that second click the list's value is read and
 * kept as a {@code CHANGE} event of kind LIST; {@link RecordingAnalyzer} turns it into one "chooses" step and drops the
 * clicks that opened and picked. Events are only ever added, never changed, so the saved recording stays append-only.
 */
final class PopListWatcher {

    private static final Logger LOG = LoggerFactory.getLogger(PopListWatcher.class);
    private static final long MAX_OPEN_MS = 30_000;

    private String openLabel;
    private String openValue = "";
    private long openTs;
    private int[] openAt;

    /** The pick events (zero or more) that follow the given newly captured events, in order. */
    List<RecordedEvent> picks(FormsRecorder forms, List<RecordedEvent> captured) {
        List<RecordedEvent> extra = new ArrayList<>();
        for (RecordedEvent e : captured) {
            if (!RecordedEvent.FORMS.equals(e.source())) {
                continue;
            }
            if (!"CLICK".equals(e.type())) {
                if ("KEY".equals(e.type()) || "CHAR".equals(e.type())) {
                    openLabel = null; // typing or a key closes the list
                }
                continue;
            }
            int[] at = ClickNamer.position(e.locator());
            if (openLabel != null && e.ts() - openTs < MAX_OPEN_MS) {
                Waits.pause(Duration.ofMillis(400)); // Forms updates the list after the release
                Optional<RecordedEvent> now = forms.listNamed(openLabel);
                boolean sameSpot = at != null && openAt != null && at[0] == openAt[0] && at[1] == openAt[1];
                if (now.isPresent() && !now.get().value().isBlank() && (sameSpot || !now.get().value().equals(openValue))) {
                    RecordedEvent pick = now.get();
                    LOG.info("Poplist '{}' set to '{}'", pick.label(), pick.value());
                    extra.add(new RecordedEvent(e.ts() + 1, pick.source(), pick.type(), pick.kind(), pick.window(),
                            pick.label(), pick.value(), ""));
                    openLabel = null;
                    continue;
                }
                openLabel = null;
            }
            if (!e.label().isBlank() && !"MENU".equals(e.kind())) {
                Optional<RecordedEvent> list = forms.listNamed(e.label());
                if (list.isPresent()) {
                    openLabel = list.get().label();
                    openValue = list.get().value();
                    openTs = e.ts();
                    openAt = at;
                }
            }
        }
        return extra;
    }

}
