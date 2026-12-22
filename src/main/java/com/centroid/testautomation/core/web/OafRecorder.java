package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.core.record.SecretLabels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;

import com.centroid.testautomation.core.Json;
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
            %s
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
              function fieldLabel(el) {
                var l = '';
                if (el.id) { var lab = document.querySelector('label[for="' + el.id + '"]'); if (lab) l = lab.textContent; }
                if (!l) l = el.getAttribute('aria-label') || el.getAttribute('title') || '';
                if (!l && el.closest) {
                  var cell = el.closest('td,th');
                  var prev = cell ? cell.previousElementSibling : null;
                  while (prev && !clean(prev.textContent)) prev = prev.previousElementSibling;
                  if (prev) l = prev.textContent;
                }
                return clean(l).replace(/:$/, '');
              }
              function valueOf(el) {
                var t = el.tagName.toLowerCase();
                if (t === 'select') return el.selectedOptions && el.selectedOptions.length ? el.selectedOptions[0].text : el.value;
                return (t === 'input' || t === 'textarea') ? el.value : (el.innerText || el.textContent);
              }
              window.__ebsFieldOf = function (el) {
                if (!el || el === document.body || el === document.documentElement) return null;
                var kind = kindOf(el), label = fieldLabel(el), loc = [];
                if (kind === 'PASSWORD' || SECRET.test(label.toLowerCase())) return {secret: true};
                if (el.id) loc.push('id:' + clean(el.id));
                if (el.name) loc.push('name:' + clean(el.name));
                return {type: 'CAPTUREREQ', kind: kind, label: label, value: clean(valueOf(el)), locator: loc.join(';')};
              };
              document.addEventListener('click', function (e) {
                if (!e.altKey) return;
                var el = e.target;
                if (!el || el.id === '__ebsStopBtn') return;
                e.preventDefault(); e.stopImmediatePropagation();
                var f = window.__ebsFieldOf(el);
                if (f && !f.secret) push(f);
              }, true);
              document.addEventListener('click', function (e) {
                var el = e.target.closest ? e.target.closest('a,button,input,select,textarea,img,[onclick],[role=button]') : e.target;
                if (!el || el.id === '__ebsStopBtn') return;
                var label = labelOf(el), kind = kindOf(el);
                if (kind === 'LINK' && label) {
                  // a link in the scrolling menu tree is named by the folders above it, so equal names stay apart
                  try { var up = window.__ebsTree.chain(el); var own = clean(el.textContent); if (up.length && own) label = up.concat([own]).join(' \\u203A '); } catch (x) {}
                }
                push({type: 'CLICK', kind: kind, label: label, value: '', locator: hints(el)});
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

    private final Supplier<Page> page;
    private volatile boolean stopRequested;

    public OafRecorder(Supplier<Page> page) {
        this.page = page;
    }

    /** True once the person pressed Ctrl+Shift+S in the recorded page. */
    public boolean stopRequested() {
        return stopRequested;
    }

    /** Installs the listener if this page does not have it yet, and returns events captured since the last poll. */
    public List<RecordedEvent> poll() {
        try {
            Page current = page.get();
            current.evaluate(asFunction(INSTALL.formatted(TreePath.DEFS, jsString(SecretLabels.REGEX))));
            Object raw = current.evaluate(asFunction(DRAIN));
            if (current.evaluate(asFunction(STOP_FLAG)) != null) {
                stopRequested = true;
            }
            List<RecordedEvent> events = raw == null ? List.<RecordedEvent>of() : parse(raw.toString());
            for (RecordedEvent e : events) {
                String hints = e.locator() == null ? "" : e.locator();
                com.centroid.testautomation.core.Decisions.recordWeb("playwright page script", e.label(), hints.isBlank()
                        ? "browser event read from the page DOM; no id, name or text hint was available, so replay falls back to the label"
                        : "read from the page DOM, not the screen; replay tries these locators in order: " + hints);
            }
            return events;
        } catch (PlaywrightException e) {
            // A page that is loading or an alert in the way: events of that moment are lost, the next poll recovers.
            LOG.debug("Browser poll failed, events of this moment may be lost: {}", firstLine(e.getMessage()));
            return List.of();
        }
    }

    /**
     * The field that has the keyboard focus in the page (the highlighted one) as a {@code CAPTUREREQ} event: its label,
     * the value shown now and id/name hints. Empty when nothing is focused, or when it is a secret field.
     */
    public java.util.Optional<RecordedEvent> focusedField() {
        try {
            Page current = page.get();
            current.evaluate(asFunction(INSTALL.formatted(TreePath.DEFS, jsString(SecretLabels.REGEX))));
            Object raw = current.evaluate("() => { var f = window.__ebsFieldOf && window.__ebsFieldOf(document.activeElement);"
                    + " if (!f || f.secret) return null; f.t = Date.now(); f.window = (document.title || '')"
                    + ".replace(/^\\u25CF RECORDING \\| /, ''); return JSON.stringify([f]); }");
            return raw == null ? java.util.Optional.empty() : parse(raw.toString()).stream().findFirst();
        } catch (PlaywrightException e) {
            LOG.debug("Could not read the focused browser field: {}", firstLine(e.getMessage()));
            return java.util.Optional.empty();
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

    /** Playwright evaluates an expression or a function; the scripts here are function bodies that {@code return}. */
    private static String asFunction(String body) {
        return "() => {" + body + "\n}";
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
