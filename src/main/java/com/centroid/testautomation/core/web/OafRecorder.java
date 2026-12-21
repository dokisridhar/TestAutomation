package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.core.record.SecretLabels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records what the user does in the browser. A small script is (re)installed on every page and queues events in
 * {@code sessionStorage}, which survives the full page loads OAF does; {@link #poll} drains the queue. Passwords
 * and fields whose name suggests a secret are masked in the page, before the value ever reaches Java.
 */
public final class OafRecorder {

    private static final Logger LOG = LoggerFactory.getLogger(OafRecorder.class);

    private static final String INSTALL = """
            if (!window.__ebsRec) {
              window.__ebsRec = true;
              var SECRET = new RegExp(%s);
              function push(ev) {
                try {
                  var q = JSON.parse(sessionStorage.getItem('__ebsq') || '[]');
                  ev.t = Date.now(); ev.window = (document.title || '').replace(/^\\u25CF RECORDING \\| /, '');
                  q.push(ev); sessionStorage.setItem('__ebsq', JSON.stringify(q));
                } catch (e) {}
              }
              function clean(s) { return (s || '').replace(/[;\\t\\r\\n]+/g, ' ').trim().substring(0, 120); }
              function labelOf(el) {
                var l = el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('alt');
                if (!l && el.id) { var lab = document.querySelector('label[for="' + el.id + '"]'); if (lab) l = lab.textContent; }
                if (!l && el.closest) { var wrap = el.closest('label'); if (wrap) l = wrap.textContent; }
                if (!l) l = el.value && /submit|button/.test(el.type || '') ? el.value : el.textContent;
                if (!l) l = el.name || el.id;
                return clean(l);
              }
              function kindOf(el) {
                var tag = el.tagName.toLowerCase(), type = (el.type || '').toLowerCase();
                if (tag === 'a') return 'LINK';
                if (tag === 'select') return 'SELECT';
                if (tag === 'textarea') return 'TEXT';
                if (tag === 'button' || type === 'submit' || type === 'button' || type === 'image') return 'BUTTON';
                if (type === 'password') return 'PASSWORD';
                if (type === 'checkbox' || type === 'radio') return 'CHECK';
                if (tag === 'input') return 'TEXT';
                return 'OTHER';
              }
              function hints(el) {
                var h = [];
                if (el.id) h.push('id:' + clean(el.id));
                if (el.name) h.push('name:' + clean(el.name));
                if (el.tagName.toLowerCase() === 'a' && el.textContent.trim()) h.push('link:' + clean(el.textContent));
                var t = clean(el.value && /submit|button/.test(el.type || '') ? el.value : el.textContent);
                if (t) h.push('text:' + t);
                return h.join(';');
              }
              document.addEventListener('click', function (e) {
                var el = e.target.closest ? e.target.closest('a,button,input,select,textarea,img,[onclick],[role=button]') : e.target;
                if (!el || el.id === '__ebsStopBtn') return;
                push({type: 'CLICK', kind: kindOf(el), label: labelOf(el), value: '', locator: hints(el)});
              }, true);
              document.addEventListener('change', function (e) {
                var el = e.target;
                if (!el || !el.tagName) return;
                var kind = kindOf(el), label = labelOf(el), value = el.value || '';
                if (kind === 'SELECT' && el.selectedOptions && el.selectedOptions.length) value = el.selectedOptions[0].text;
                if (kind === 'CHECK') { value = el.checked ? 'checked' : 'unchecked'; }
                if (kind === 'PASSWORD' || SECRET.test(label.toLowerCase())) value = value ? '*' : '';
                push({type: 'CHANGE', kind: kind, label: label, value: clean(value), locator: hints(el)});
              }, true);
              document.addEventListener('keydown', function (e) {
                if (e.ctrlKey && e.shiftKey && !e.altKey && !e.metaKey && e.code === 'KeyS') {
                  e.preventDefault(); e.stopPropagation();
                  try { sessionStorage.setItem('__ebsstop', '1'); } catch (x) {}
                }
              }, true);
              function titled() {
                var p = "\u25CF RECORDING | ";
                if (document.title.indexOf(p) !== 0) document.title = p + document.title;
              }
              function stopButton() {
                var b = document.getElementById('__ebsStopBtn');
                if (b || !document.body) return;
                b = document.createElement('button');
                b.id = '__ebsStopBtn'; b.type = 'button';
                b.textContent = '\u25A0 Stop recording (Ctrl+Shift+S)';
                b.style.cssText = 'position:fixed;right:12px;bottom:12px;z-index:2147483647;background:#c62828;color:#fff;'
                  + 'border:0;border-radius:6px;padding:8px 14px;font:bold 13px sans-serif;cursor:pointer;box-shadow:0 2px 8px rgba(0,0,0,.4)';
                b.addEventListener('click', function (e) {
                  e.preventDefault(); e.stopPropagation();
                  try { sessionStorage.setItem('__ebsstop', '1'); } catch (x) {}
                  b.textContent = 'Stopping\u2026'; b.disabled = true;
                }, true);
                document.body.appendChild(b);
              }
              titled(); stopButton(); setInterval(function () { titled(); stopButton(); }, 1000);
            }
            return true;
            """;

    private static final String DRAIN = "var q = sessionStorage.getItem('__ebsq'); sessionStorage.removeItem('__ebsq'); return q;";

    private static final String STOP_FLAG = "var s = sessionStorage.getItem('__ebsstop'); sessionStorage.removeItem('__ebsstop'); return s;";

    private final WebDriver driver;
    private volatile boolean stopRequested;

    public OafRecorder(WebDriver driver) {
        this.driver = driver;
    }

    /** True once the person pressed Ctrl+Shift+S in the recorded page. */
    public boolean stopRequested() {
        return stopRequested;
    }

    /** Installs the listener if this page does not have it yet, and returns events captured since the last poll. */
    public List<RecordedEvent> poll() {
        if (!(driver instanceof JavascriptExecutor js)) {
            return List.of();
        }
        try {
            js.executeScript(INSTALL.formatted(jsString(SecretLabels.REGEX)));
            Object raw = js.executeScript(DRAIN);
            if (js.executeScript(STOP_FLAG) != null) {
                stopRequested = true;
            }
            return raw == null ? List.of() : parse(raw.toString());
        } catch (WebDriverException e) {
            // A page that is loading or an alert in the way: events of that moment are lost, the next poll recovers.
            LOG.debug("Browser poll failed, events of this moment may be lost: {}", firstLine(e.getMessage()));
            return List.of();
        }
    }

    /** Parses the queue the page script produced. Masks again so a damaged script can never leak a secret. */
    public static List<RecordedEvent> parse(String json) {
        List<RecordedEvent> out = new ArrayList<>();
        Object parsed;
        try {
            parsed = new Json().toType(json, Object.class);
        } catch (RuntimeException e) {
            LOG.debug("Could not read the browser's event queue ({}): {} characters dropped", e.getClass().getSimpleName(), json.length());
            return out;
        }
        if (!(parsed instanceof List<?> list)) {
            LOG.debug("The browser's event queue was not a list, dropped");
            return out;
        }
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                continue;
            }
            String kind = str(m.get("kind"));
            String label = str(m.get("label"));
            String value = str(m.get("value"));
            if ("PASSWORD".equals(kind) || SecretLabels.looksSecret(label)) {
                value = value.isEmpty() ? "" : "*";
            }
            Object t = m.get("t");
            long ts = t instanceof Number n ? n.longValue() : 0L;
            out.add(new RecordedEvent(ts, RecordedEvent.OAF, str(m.get("type")), kind, str(m.get("window")), label, value,
                    str(m.get("locator"))));
        }
        return out;
    }

    private static String firstLine(String s) {
        return s == null ? "" : s.lines().findFirst().orElse("");
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    private static String jsString(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }
}
