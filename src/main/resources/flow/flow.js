// Flow chart of a scenario, drawn from its step text. Shared by the GUI (Project, Run tests) and the HTML report:
// both inline this file, so there is one drawing code. It needs a global esc(text) that escapes & < > ".
//
// flowSvg(sc, run)
//   sc  = {steps: [text, ...], examples: [row, ...]}
//   run = optional result of a run: {steps: [status per step]} where status is passed, warning, failed or notrun.
//         With it the chart shows the path that actually ran (green), what failed, what did not run, which branch of
//         every condition was taken (with counts) and what happened to each item of a loop.

function flowKindOf(t) {
  if (/skips the rest of the item if|stops the scenario if/.test(t)) return 'decision';
  if (/logs in|login page|Home Page should be displayed/i.test(t)) return 'Log in';
  if (/^in Forms|Forms window|Oracle Forms/i.test(t)) return 'Oracle Forms';
  return 'Web page';
}

function flowVars(t) {
  const sets = [], uses = [];
  let m = /captures the .* as "([^"]+)"$/.exec(t); if (m) sets.push(m[1]);
  m = /captures the (Forms status bar|page) message as "([^"]+)"/.exec(t); if (m && !sets.includes(m[2])) sets.push(m[2]);
  m = /sets the value "([^"]+)" to/.exec(t); if (m) sets.push(m[1]);
  for (const x of t.matchAll(/\{([A-Za-z][A-Za-z0-9_-]*)(?:\.[A-Za-z]+)?(?:\[[A-Za-z0-9]+\])?\}/g)) if (!uses.includes(x[1])) uses.push(x[1]);
  return {sets, uses};
}

// Nodes, loops and conditions. Every node keeps refs: step numbers (plain nodes) or positions inside the item block
// (loop nodes), so a run's per-step results can be mapped back onto it.
function flowClean(t) { return t.replace(/^\(Background\)\s+/, '').replace(/^(Given|When|Then|And|But)\s+/, ''); }

function buildFlow(rawSc) {
  const sc = {steps: rawSc.steps.map(flowClean), examples: rawSc.examples};
  // 1. top-level sequence: plain steps and item blocks (begins item ... finishes the item); consecutive blocks are one loop
  const seq = []; let block = null;
  sc.steps.forEach((t, i) => {
    const b = /the user begins item (.+)$/.exec(t);
    if (b) { block = {item: b[1].trim(), steps: [], idx: []}; return; }
    if (block && /the user finishes the item/.test(t)) {
      const norm = x => x.steps.map(v => v.split(x.item).join('\u00a7'));
      const prev = seq[seq.length - 1];
      if (prev && prev.loop) {
        prev.count++;
        prev.iters.push({item: block.item, idx: block.idx});
        const base = norm(prev.first), mine = norm(block), left = mine.slice();
        const missing = base.filter(v => { const k = left.indexOf(v); if (k >= 0) { left.splice(k, 1); return false; } return true; });
        if (missing.length || left.length) prev.diffs.push({item: block.item, missing, extra: left});
      } else seq.push({loop: true, count: 1, steps: block.steps, idx: block.idx, item: block.item, first: block, diffs: [], iters: [{item: block.item, idx: block.idx}]});
      block = null; return;
    }
    if (block) { block.steps.push(t); block.idx.push(i); } else seq.push({step: t, idx: i});
  });
  // 2. nodes
  const nodes = [], loops = [];
  const add = (texts, refs, loopId) => texts.forEach((t, k) => {
    const kind = flowKindOf(t), last = nodes[nodes.length - 1], v = flowVars(t);
    if (last && kind !== 'decision' && last.kind === kind && last.loop === loopId) {
      last.steps.push(t); last.refs.push(refs[k]);
      v.sets.forEach(x => last.sets.includes(x) || last.sets.push(x)); v.uses.forEach(x => last.uses.includes(x) || last.uses.push(x));
      return;
    }
    nodes.push({kind, steps: [t], refs: [refs[k]], sets: v.sets, uses: v.uses, loop: loopId});
  });
  seq.forEach(e => {
    if (e.loop) {
      const id = loops.length;
      loops.push({id, label: 'For each item' + (e.count > 1 ? ' (' + e.count + ' items)' : ' ' + e.item), outer: false, diffs: e.diffs, iters: e.iters});
      add(e.steps, e.steps.map((_, k) => k), id);
    } else add([e.step], [e.idx], null);
  });
  if (sc.examples && sc.examples.length > 1) loops.push({id: loops.length, label: 'For each example row (' + (sc.examples.length - 1) + ' rows)', outer: true, diffs: [], iters: []});
  return {nodes, loops, steps: sc.steps};
}

// Older runs flag a skipped step only in the item summary (result NO_DATA or ERROR, skippedSteps = n), not step by step.
// For those items, the n steps after the condition did not run, and the condition itself carries the warning or error.
function flowResolveRun(f, run) {
  const steps = run.steps.slice(), items = run.items || [];
  f.loops.filter(l => !l.outer).forEach(l => l.iters.forEach((it, k) => {
    const name = it.item.replace(/"/g, '');
    const item = items.find(x => String(x.item) === name) || items[k];
    if (!item || item.result === 'DONE') return;
    const dec = it.idx.findIndex(i => /skips the rest of the item if/.test(f.steps[i]));
    if (dec < 0) return;
    const at = it.idx[dec];
    if (steps[at] === 'passed') steps[at] = item.result === 'ERROR' ? 'failed' : 'warning';
    for (let j = 1; j <= (item.skippedSteps || 0); j++) {
      const i = it.idx[dec + j];
      if (i !== undefined && steps[i] !== 'failed') steps[i] = 'notrun';
    }
  }));
  return {steps};
}

// What a run did with one node: its worst state, in how many items it ran, and for a condition how often each branch was taken.
function flowNodeRun(n, f, run) {
  const lp = n.loop === null ? null : f.loops[n.loop];
  const at = k => k === undefined ? 'notrun' : (run.steps[k] || 'notrun');
  const places = lp ? lp.iters.map(it => it.idx) : [null];
  const states = [], ranIn = [];
  places.forEach(idx => {
    const mine = n.refs.map(r => at(idx ? idx[r] : r));
    states.push(...mine);
    ranIn.push(mine.some(s => s !== 'notrun'));
  });
  const state = states.includes('failed') ? 'failed' : states.includes('warning') ? 'warning' : states.some(s => s !== 'notrun') ? 'passed' : 'notrun';
  const out = {state, ran: ranIn.filter(Boolean).length, of: places.length, yes: 0, no: 0, missing: ranIn.map((r, k) => r ? 0 : k + 1).filter(Boolean)};
  if (n.kind === 'decision') {
    places.forEach(idx => {
      const r = n.refs[0];
      if (at(idx ? idx[r] : r) === 'notrun') return;
      const nextAt = idx ? idx[r + 1] : r + 1;
      if (nextAt !== undefined && at(nextAt) !== 'notrun') out.no++; else out.yes++;
    });
  }
  return out;
}

// done: all steps ran; skipped: left early by a condition; failed; warning; notrun
function flowIterState(it, run) {
  const st = it.idx.map(i => run.steps[i] || 'notrun');
  if (st.includes('failed')) return 'failed';
  if (st.every(s => s === 'notrun')) return 'notrun';
  if (st.includes('notrun')) return 'skipped';
  return st.includes('warning') ? 'warning' : 'done';
}

function flowSvg(sc, run) {
  const f = buildFlow(sc); if (!f.nodes.length) return '';
  const W = 230, H = run ? 70 : 56, DH = 70, GAP = 30, X = 56, PILL = 150, GAPX = 62;
  const cut = (t, n) => t.length > n ? t.slice(0, n - 1) + '...' : t;
  const CHIPS = run ? 26 : 0; // room under a loop heading for one chip per item
  if (run) run = flowResolveRun(f, run);
  const info = f.nodes.map(n => run ? flowNodeRun(n, f, run) : null);
  const ran = i => !run || info[i].state !== 'notrun';
  const PAL = {passed: ['#d9f2e0', '#2e9e57'], warning: ['#fff1c2', '#c98a00'], failed: ['#fbd5d0', '#d33c2f'], notrun: ['#f1f2f4', '#b9bfc9']};
  let y = f.loops.some(l => l.outer) ? 40 : 14;
  const boxes = [];
  f.nodes.forEach((n, i) => {
    const prev = boxes[i - 1];
    if (prev && prev.n.loop !== n.loop) y += 14; // room for loop borders
    if (n.loop !== null && (!prev || prev.n.loop !== n.loop)) y += 22 + CHIPS;
    const h = n.kind === 'decision' ? DH : H;
    boxes.push({n, y, h}); y += h + GAP;
  });
  const right = X + W + GAPX + PILL;
  const arcs = [];
  f.nodes.forEach((n, j) => n.uses.forEach(v => { const i = f.nodes.findIndex((m, k) => k < j && m.sets.includes(v)); if (i >= 0) arcs.push({i, j, v}); }));
  const width = right + 30 + arcs.length * 14 + 40;
  const GREEN = '#2e9e57', GREY = '#aab1bd', ARROW = '#667';
  let g = '', e = '';
  // loops: dashed frames, one chip per item (run only) and a back arrow
  f.loops.forEach(l => {
    const idx = f.nodes.map((n, i) => l.outer ? i : n.loop === l.id ? i : -1).filter(i => i >= 0);
    if (!idx.length) return;
    const first = boxes[idx[0]], last = boxes[idx[idx.length - 1]];
    const top = first.y - (l.outer ? 30 : 22 + CHIPS), bot = last.y + last.h + 10;
    const lx = l.outer ? 6 : 24, rw = X + W + GAPX + PILL + (l.outer ? 22 : 10) - lx;
    g += '<rect x="' + lx + '" y="' + top + '" width="' + rw + '" height="' + (bot - top) + '" rx="10" fill="none" stroke="#7b61c4" stroke-width="1.5" stroke-dasharray="6 4"/><text x="' + (X + W / 2 + 12) + '" y="' + (top + 14) + '" fill="#5b45a4" font-weight="600">&#8635; ' + esc(cut(l.label, 44)) + '</text>' +
      (l.diffs.length ? '<text x="' + (lx + rw - 10) + '" y="' + (top + 14) + '" text-anchor="end" fill="#b26a00" font-weight="600"><title>' + esc(l.diffs.map(d => 'Item ' + d.item + ' differs from the first item.' + (d.missing.length ? ' Missing: ' + d.missing.join('; ') : '') + (d.extra.length ? ' Extra: ' + d.extra.join('; ') : '')).join('\n').replace(/\u00a7/g, 'item')) + '</title>&#9888; ' + l.diffs.length + (l.diffs.length === 1 ? ' item differs' : ' items differ') + '</text>' : '');
    if (run && !l.outer) {
      const SYM = {done: ['#d9f2e0', '#2e9e57', '\u2713', 'ran fully'], skipped: ['#fff1c2', '#c98a00', 'skipped', 'left early by a condition'], failed: ['#fbd5d0', '#d33c2f', '\u2717 failed', 'failed'], warning: ['#fff1c2', '#c98a00', '\u2713 warning', 'ran with a warning'], notrun: ['#f1f2f4', '#b9bfc9', 'not run', 'did not run']};
      const CW = 124, room = Math.max(1, Math.floor((rw - 20) / (CW + 6)));
      const shown = l.iters.length > room ? room - 1 : l.iters.length;
      l.iters.slice(0, shown).forEach((it, k) => {
        const st = flowIterState(it, run), c = SYM[st], cx = lx + 10 + k * (CW + 6);
        g += '<g><title>' + esc('Item ' + (k + 1) + ': ' + it.item.replace(/"/g, '') + ' - ' + c[3]) + '</title><rect x="' + cx + '" y="' + (top + 22) + '" width="' + CW + '" height="20" rx="10" fill="' + c[0] + '" stroke="' + c[1] + '" stroke-width="1.5"/><text x="' + (cx + CW / 2) + '" y="' + (top + 36) + '" text-anchor="middle" font-size="11">' + esc((k + 1) + ' ' + cut(it.item.replace(/"/g, ''), 8) + ' ' + c[2]) + '</text></g>';
      });
      if (shown < l.iters.length) {
        const rest = l.iters.slice(shown), counts = {};
        rest.forEach(it => { const s = flowIterState(it, run); counts[s] = (counts[s] || 0) + 1; });
        g += '<text x="' + (lx + 10 + shown * (CW + 6)) + '" y="' + (top + 36) + '" font-size="11" fill="#445"><title>' + esc(Object.entries(counts).map(([k, v]) => v + ' ' + SYM[k][3]).join(', ')) + '</title>+' + rest.length + ' more</text>';
      }
    }
    const y1 = last.y + last.h / 2, y2 = first.y + first.h / 2;
    const back = run ? (l.iters.length > 1 && l.iters.slice(0, -1).some(it => flowIterState(it, run) !== 'notrun') ? GREEN : GREY) : '#7b61c4';
    e += '<path d="M' + X + ',' + y1 + ' H' + (lx + 8) + ' V' + y2 + ' H' + (X - 2) + '" fill="none" stroke="' + back + '" stroke-width="1.5" marker-end="url(#fb)"/>';
  });
  boxes.forEach((b, i) => {
    if (!i) return;
    const prevDecision = boxes[i - 1].n.kind === 'decision';
    const used = run ? (prevDecision ? info[i - 1].no > 0 : ran(i - 1) && ran(i)) : true;
    e += '<line x1="' + (X + W / 2) + '" y1="' + (boxes[i - 1].y + boxes[i - 1].h) + '" x2="' + (X + W / 2) + '" y2="' + b.y + '" stroke="' + (run ? (used ? GREEN : GREY) : ARROW) + '" stroke-width="' + (run && used ? 2.5 : 1.5) + '" ' + (run && !used ? 'stroke-dasharray="4 3" ' : '') + 'marker-end="url(#fb)"/>';
  });
  const col = {'Log in': '#e8f0ff', 'Web page': '#eef4ff', 'Oracle Forms': '#f3ecff', decision: '#fff7e0'};
  boxes.forEach((b, i) => {
    const n = b.n, x = X, tip = '<title>' + esc(n.steps.join('\n')) + '</title>', r = info[i];
    const pal = run ? PAL[r.state] : null, sw = run && r.state === 'passed' ? 2.5 : 1.5;
    const dim = run && r.state === 'notrun' ? ' opacity="0.65"' : '';
    if (n.kind === 'decision') {
      const t = n.steps[0], skip = /skips the rest/.test(t), cond = (/ if (.*)$/.exec(t) || ['', t])[1].replace(/"/g, '').replace(/^the Forms status bar reports /, 'status bar: ');
      g += '<g' + dim + '>' + tip + '<polygon points="' + (x + W / 2) + ',' + b.y + ' ' + (x + W) + ',' + (b.y + b.h / 2) + ' ' + (x + W / 2) + ',' + (b.y + b.h) + ' ' + x + ',' + (b.y + b.h / 2) + '" fill="' + (run ? pal[0] : col.decision) + '" stroke="' + (run ? pal[1] : '#c98a00') + '" stroke-width="' + sw + '"/><text x="' + (x + W / 2) + '" y="' + (b.y + b.h / 2 + 4) + '" text-anchor="middle" font-weight="600">' + esc(cut(cond, 28)) + '?</text></g>';
      const px = x + W + GAPX, py = b.y + (b.h - 36) / 2, yesUsed = run && r.yes > 0;
      e += '<line x1="' + (x + W) + '" y1="' + (b.y + b.h / 2) + '" x2="' + px + '" y2="' + (b.y + b.h / 2) + '" stroke="' + (run ? (yesUsed ? GREEN : GREY) : ARROW) + '" stroke-width="' + (yesUsed ? 2.5 : 1.5) + '" ' + (run && !yesUsed ? 'stroke-dasharray="4 3" ' : '') + 'marker-end="url(#fb)"/><text x="' + (x + W + 8) + '" y="' + (b.y + b.h / 2 - 5) + '" font-weight="600" fill="' + (yesUsed ? '#1f7a43' : '#445') + '">Yes' + (run ? ' x' + r.yes : '') + '</text>';
      g += '<rect x="' + px + '" y="' + py + '" width="' + PILL + '" height="36" rx="18" fill="' + (yesUsed ? '#d9f2e0' : run ? '#f1f2f4' : '#fdecea') + '" stroke="' + (yesUsed ? GREEN : run ? '#b9bfc9' : '#d33c2f') + '" stroke-width="1.5"/><text x="' + (px + PILL / 2) + '" y="' + (py + 22) + '" text-anchor="middle">' + (skip ? (n.loop !== null ? 'Skip to next item' : 'Skip rest of item') : 'Stop scenario') + '</text>';
      e += '<text x="' + (x + W / 2 + 8) + '" y="' + (b.y + b.h + 18) + '" font-weight="600" fill="' + (run && r.no > 0 ? '#1f7a43' : '#445') + '">No' + (run ? ' x' + r.no : '') + '</text>';
    } else {
      const badges = (n.sets.length ? 'sets ' + n.sets.map(v => '{' + v + '}').join(' ') : '') + (n.sets.length && n.uses.length ? '  ' : '') + (n.uses.length ? 'uses ' + n.uses.map(v => '{' + v + '}').join(' ') : '');
      const label = {passed: 'ran', warning: 'ran with a warning', failed: 'FAILED', notrun: 'did not run'}[run ? r.state : 'passed'];
      const runLine = run ? (n.loop !== null && r.state !== 'notrun' ? 'ran in ' + r.ran + ' of ' + r.of + ' items' + (r.missing.length && r.missing.length <= 3 ? ' (not in ' + r.missing.join(', ') + ')' : '') + (r.state === 'failed' ? ', failed' : '') : label) : '';
      g += '<g' + dim + '>' + tip + '<rect x="' + x + '" y="' + b.y + '" width="' + W + '" height="' + b.h + '" rx="8" fill="' + (run ? pal[0] : col[n.kind]) + '" stroke="' + (run ? pal[1] : '#8893a7') + '" stroke-width="' + sw + '"/><text x="' + (x + W / 2) + '" y="' + (b.y + 21) + '" text-anchor="middle" font-weight="600">' + esc(n.kind) + ' (' + n.steps.length + (n.steps.length === 1 ? ' step)' : ' steps)') + '</text>' +
        '<text x="' + (x + W / 2) + '" y="' + (b.y + 38) + '" text-anchor="middle" fill="#445" font-size="11">' + esc(cut(n.steps[0].replace(/^in Forms /, ''), 36)) + '</text>' +
        (badges ? '<text x="' + (x + W / 2) + '" y="' + (b.y + 51) + '" text-anchor="middle" fill="#0b6b6b" font-size="11">' + esc(cut(badges, 40)) + '</text>' : '') +
        (run ? '<text x="' + (x + W / 2) + '" y="' + (b.y + 65) + '" text-anchor="middle" font-size="11" font-weight="600" fill="' + (r.state === 'failed' ? '#b02a1f' : r.state === 'passed' ? '#1f7a43' : r.state === 'warning' ? '#8a5d00' : '#7a8290') + '">' + esc(runLine) + '</text>' : '') + '</g>';
    }
  });
  // captured values travelling from the step that makes them to the step that uses them
  arcs.forEach((a, k) => {
    const A = boxes[a.i], B = boxes[a.j], ax = right + 14 + k * 14;
    const ay = A.y + A.h * (A.n.kind === 'decision' ? .3 : .5) + 6, by = B.y + B.h * (B.n.kind === 'decision' ? .3 : .5) - 6;
    const ax0 = A.n.kind === 'decision' ? X + W * .75 : X + W, bx0 = B.n.kind === 'decision' ? X + W * .75 : X + W;
    e += '<path d="M' + ax0 + ',' + ay + ' H' + ax + ' V' + by + ' H' + (bx0 + 3) + '" fill="none" stroke="#0b8a8a" stroke-width="1.3" stroke-dasharray="4 3" marker-end="url(#fv)"/><text x="' + (ax + 3) + '" y="' + ((ay + by) / 2) + '" fill="#0b6b6b" font-size="11" transform="rotate(90 ' + (ax + 3) + ' ' + ((ay + by) / 2) + ')">{' + esc(a.v) + '}</text>';
  });
  const legend = run
    ? 'Green = ran, amber = warning or an item left early, red = failed, grey = did not run. Yes / No show how many times each branch was taken. The chips under a loop heading show what happened to each item.'
    : 'Boxes group steps on the same screen. Diamonds are conditions. Purple dashed frames are loops (back arrow = next item). Teal dashed arrows carry a captured value to the step that uses it.';
  return '<svg xmlns="http://www.w3.org/2000/svg" width="' + width + '" height="' + (y + 6) + '" font-family="system-ui,sans-serif" font-size="12"><defs><marker id="fb" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#667"/></marker><marker id="fv" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#0b8a8a"/></marker></defs>' + e + g + '</svg>' +
    '<div class="hint" style="margin:2px 0 6px">' + legend + '</div>';
}
