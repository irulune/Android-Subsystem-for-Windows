(() => {
  const $ = s => document.querySelector(s), $$ = s => [...document.querySelectorAll(s)];
  const root = document.documentElement, area = $('#area'), panel = $('#panel'), list = $('#list'), bc = $('#bc'), stat = $('#stat'), themeBtn = $('#theme'), wzb = $('#wzb');
  const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text) n.textContent = text; return n; };
  const btn = (text, fn) => { const b = el('button', 'mini', text); b.type = 'button'; b.onclick = fn; return b; };

  // Theme: follows the system until the visitor picks one. The choice is remembered when storage is available.
  let saved = null;
  try { saved = localStorage.getItem('asw-theme'); } catch (e) {}
  const setTheme = (t, keep) => {
    root.dataset.theme = t;
    themeBtn.textContent = t === 'dark' ? 'Light' : 'Dark';
    themeBtn.setAttribute('aria-label', 'Switch to ' + (t === 'dark' ? 'light' : 'dark') + ' theme');
    if (keep) try { localStorage.setItem('asw-theme', t); } catch (e) {}
  };
  setTheme(saved || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'));
  themeBtn.onclick = () => setTheme(root.dataset.theme === 'dark' ? 'light' : 'dark', true);

  // What the first window shows at each step. Example values only: no file is inspected on this page.
  const STEPS = [
    { t: 'ASW / Import', h: 'example-setup.exe', kv: [['Source', 'Android file picker'], ['Copied to', 'app-private storage'], ['Duplicates', 'name + SHA-256']], n: 'Next: inspect' },
    { t: 'ASW / Confirm install', h: 'Review before anything runs', kv: [['Format', 'PE32+ / x86-64 / GUI'], ['Installer', 'Inno Setup'], ['Status', 'Waiting for you']], n: 'Confirm' },
    { t: 'ASW / Prefix', h: 'A prefix for this app only', kv: [['Location', 'prefixes/<id>'], ['Marker', '.asw-prefix.json'], ['Shared with', 'no other app']], n: 'Next: runtime' },
    { t: 'ASW / Runtime', h: 'Runtime check', kv: [['Wine WoW64', 'not bundled'], ['Box64', 'not bundled'], ['Mesa / GL', 'not bundled'], ['X11 bridge', 'not bundled']], n: 'Next: launch' },
    { t: 'ASW / Launch', h: 'Launch in its own window', kv: [['Window', 'own, movable, resizable'], ['Minimize', 'into the ASW ball'], ['No runtime', 'RuntimeUnavailable']], n: 'Start over' }
  ];
  // [left, top, width, height] in percent of the desk: wide layout, then narrow layout
  const layout = { wz: [[3, 4, 54, 58], [3, 2, 94, 56]], app: [[40, 38, 55, 44], [8, 40, 86, 34]], note: [[5, 68, 46, 28], [4, 72, 66, 25]] };
  const narrow = () => matchMedia('(max-width: 899px)').matches;
  let z = 10;

  const clamp = w => {
    const s = w.el.style;
    s.left = Math.max(0, Math.min(area.clientWidth - w.el.offsetWidth, parseFloat(s.left) || 0)) + 'px';
    s.top = Math.max(0, Math.min(area.clientHeight - w.el.offsetHeight, parseFloat(s.top) || 0)) + 'px';
  };
  const focus = w => { W.forEach(o => o.el.classList.toggle('on', o === w)); w.el.style.zIndex = ++z; if (!w.max) clamp(w); };

  const W = $$('.win').map(node => {
    const tb = node.querySelector('.tb'), t = node.querySelector('.t'), tl = el('span', 'tl'), grip = el('i', 'grip');
    const w = { id: node.dataset.id, el: node, t, title: t.textContent, state: 'open', max: false, saved: null };
    [['x', 'Close'], ['m', 'Minimize to the ASW ball'], ['z', 'Maximize or restore']].forEach(([k, label]) => {
      const b = el('button', 'dot ' + k); b.type = 'button'; b.title = label; b.setAttribute('aria-label', label);
      b.onclick = e => { e.stopPropagation(); act(w, k); };
      tl.append(b);
    });
    tb.prepend(tl); node.append(grip);
    node.addEventListener('pointerdown', () => focus(w));
    // Pointer tracking shared by the title bar (move) and the corner grip (resize); works with mouse, pen and touch.
    const track = (handle, start, move) => handle.addEventListener('pointerdown', e => {
      if (e.target.closest('.dot') || w.max) return;
      e.preventDefault(); focus(w);
      const s = start(e), mv = ev => move(ev, s);
      const up = () => ['pointermove', 'pointerup', 'pointercancel'].forEach((n, i) => handle.removeEventListener(n, i ? up : mv));
      handle.setPointerCapture(e.pointerId);
      handle.addEventListener('pointermove', mv); handle.addEventListener('pointerup', up); handle.addEventListener('pointercancel', up);
    });
    track(tb, e => [e.clientX - node.offsetLeft, e.clientY - node.offsetTop], (e, [dx, dy]) => {
      node.style.left = Math.max(0, Math.min(area.clientWidth - node.offsetWidth, e.clientX - dx)) + 'px';
      node.style.top = Math.max(0, Math.min(area.clientHeight - node.offsetHeight, e.clientY - dy)) + 'px';
    });
    track(grip, e => [e.clientX, e.clientY, node.offsetWidth, node.offsetHeight], (e, [x, y, w0, h0]) => {
      node.style.width = Math.max(190, Math.min(area.clientWidth - node.offsetLeft, w0 + e.clientX - x)) + 'px';
      node.style.height = Math.max(120, Math.min(area.clientHeight - node.offsetTop, h0 + e.clientY - y)) + 'px';
    });
    return w;
  });
  const by = id => W.find(w => w.id === id), wz = by('wz'), ap = by('app');

  const place = (w, r) => {
    const a = area.clientWidth, h = area.clientHeight;
    Object.assign(w.el.style, { left: r[0] * a / 100 + 'px', top: r[1] * h / 100 + 'px', width: r[2] * a / 100 + 'px', height: r[3] * h / 100 + 'px' });
  };

  const act = (w, k) => {
    if (k === 'x' || k === 'm') {
      w.state = k === 'x' ? 'closed' : 'min';
      w.el.hidden = true;
    } else {
      const s = w.el.style;
      if (!w.max) {
        w.saved = [s.left, s.top, s.width, s.height];
        Object.assign(s, { left: '8px', top: '8px', width: area.clientWidth - 16 + 'px', height: area.clientHeight - 16 + 'px' });
      } else {
        [s.left, s.top, s.width, s.height] = w.saved;
      }
      w.max = !w.max;
      focus(w);
    }
    draw();
  };

  const reopen = w => { w.state = 'open'; w.el.hidden = false; focus(w); panel.hidden = true; draw(); };

  const draw = () => {
    const nOpen = W.filter(w => w.state === 'open').length, nMin = W.filter(w => w.state === 'min').length;
    stat.textContent = `${nOpen} open / ${nMin} in the ball`;
    bc.hidden = !nMin; bc.textContent = nMin;
    const rows = W.filter(w => w.state !== 'closed').map(w => {
      const row = el('div', 'row'), name = el('span', '', w.title + (w.state === 'min' ? ' (in the ball)' : ''));
      row.append(name, btn(w.state === 'min' ? 'Restore' : 'Focus', () => reopen(w)), btn('Close', () => act(w, 'x')));
      return row;
    });
    if (!rows.length) rows.push(el('p', '', 'Everything is closed. Hit Reset.'));
    list.replaceChildren(...rows);
  };

  // The walkthrough drives the first window; step 5 opens a second window for the "program".
  const stepLis = $$('#steps li');
  const render = i => {
    const s = STEPS[i], dl = el('dl');
    s.kv.forEach(([k, v]) => { const d = el('div'); d.append(el('dt', '', k), el('dd', '', v)); dl.append(d); });
    wz.title = s.t; wz.t.textContent = s.t;
    wzb.replaceChildren(el('h3', '', s.h), dl, btn(s.n, () => go((i + 1) % STEPS.length)), el('p', 'ex', 'Example values for illustration. No file is being inspected.'));
  };
  const go = i => {
    stepLis.forEach((li, k) => { li.classList.toggle('on', k === i); li.firstElementChild.setAttribute('aria-current', k === i ? 'step' : 'false'); });
    render(i);
    wz.state = 'open'; wz.el.hidden = false;
    if (i === 4) { ap.state = 'open'; ap.el.hidden = false; focus(ap); }
    else { ap.state = 'closed'; ap.el.hidden = true; focus(wz); }
    draw();
  };
  stepLis.forEach((li, k) => { li.firstElementChild.onclick = () => go(k); });

  const reset = () => {
    W.forEach(w => { w.state = 'open'; w.max = false; w.el.hidden = false; place(w, layout[w.id][narrow() ? 1 : 0]); });
    panel.hidden = true;
    go(0);
  };

  $('#ball').onclick = () => { panel.hidden = !panel.hidden; };
  $('#pc').onclick = () => { panel.hidden = true; };
  $('#reset').onclick = reset;
  document.addEventListener('keydown', e => { if (e.key === 'Escape') panel.hidden = true; });
  addEventListener('resize', () => W.forEach(w => {
    if (w.el.hidden) return;
    if (w.max) Object.assign(w.el.style, { width: area.clientWidth - 16 + 'px', height: area.clientHeight - 16 + 'px' });
    else clamp(w);
  }));
  reset();
})();
