package com.centroid.testautomation.core.web;

/**
 * Names a link inside an indented menu tree (the EBS Home responsibility/function tree) by the folders above it, for
 * example {@code Purchasing, Vision Operations (USA) › Requisitions › Requisitions}. The same label can then appear at
 * any depth without being confused.
 *
 * <p>The tree is scrolled inside its own box, so the box is found as the nearest ancestor with {@code overflow-y:
 * auto|scroll}. Depth comes from the indentation of the link text (a step deeper is more than 12 px to the right),
 * which does not depend on whether the page uses nested lists or a flat list. The recorder and the replay use the
 * same script, so a recorded path always means what replay looks for.
 */
public final class TreePath {

    /** Separator inside a recorded path; unlikely in a real menu label. */
    public static final String SEP = " \u203A ";

    /**
     * Defines {@code window.__ebsTree}: {@code chain(a)} = labels of the folders above link {@code a} (empty when it is
     * not in a scrolling tree); {@code find(path)} = marks the matching visible link with {@code data-ebs-target} and
     * returns {@code {n: matches, open: true when the next visible link is deeper (a folder that is already expanded)}}.
     */
    public static final String DEFS = """
            if (!window.__ebsTree) {
              (function () {
                var SEP = ' \\u203A ', STEP = 12;
                function clean(s) { return (s || '').replace(/[;\\t\\r\\n]+/g, ' ').replace(/\\s+/g, ' ').trim().substring(0, 120); }
                function shown(a) {
                  var r = a.getBoundingClientRect();
                  return r.width > 0 && r.height > 0 && getComputedStyle(a).visibility !== 'hidden';
                }
                function boxOf(el) {
                  for (var p = el.parentElement; p && p !== document.body; p = p.parentElement) {
                    if (/(auto|scroll)/.test(getComputedStyle(p).overflowY)) return p;
                  }
                  return null;
                }
                function links(box) {
                  return Array.prototype.filter.call(box.querySelectorAll('a'), function (a) { return shown(a) && clean(a.textContent); });
                }
                function chain(a) {
                  var box = boxOf(a);
                  if (!box) return [];
                  var all = links(box), i = all.indexOf(a), out = [];
                  if (i < 0) return [];
                  var left = a.getBoundingClientRect().left;
                  for (var j = i - 1; j >= 0; j--) {
                    var l = all[j].getBoundingClientRect().left;
                    if (l < left - STEP) { out.unshift(clean(all[j].textContent)); left = l; }
                  }
                  return out;
                }
                function find(path) {
                  Array.prototype.forEach.call(document.querySelectorAll('[data-ebs-target]'), function (e) { e.removeAttribute('data-ebs-target'); });
                  var parts = path.split(SEP), want = parts.slice(0, -1).join(SEP), last = parts[parts.length - 1], hits = [];
                  Array.prototype.forEach.call(document.querySelectorAll('a'), function (a) {
                    if (clean(a.textContent) === last && shown(a) && chain(a).join(SEP) === want) hits.push(a);
                  });
                  if (!hits.length) return {n: 0, open: false};
                  var a = hits[0], open = false, box = boxOf(a);
                  if (box) {
                    var all = links(box), i = all.indexOf(a);
                    open = i >= 0 && i + 1 < all.length
                      && all[i + 1].getBoundingClientRect().left > a.getBoundingClientRect().left + STEP;
                  }
                  a.setAttribute('data-ebs-target', '1');
                  return {n: hits.length, open: open};
                }
                window.__ebsTree = {chain: chain, find: find};
              })();
            }
            """;

    private TreePath() {
    }

    public static boolean isPath(String label) {
        return label != null && label.contains(SEP);
    }
}
