(() => {
  const $ = s => document.querySelector(s);
  const root = document.documentElement;
  const area = $('#area'), panel = $('#panel'), list = $('#list'), bc = $('#bc'), stat = $('#stat'), themeBtn = $('#theme');

  const setTheme = t => { root.dataset.theme = t; themeBtn.textContent = t === 'dark' ? 'Light mode' : 'Dark mode'; };
  setTheme(matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
  themeBtn.onclick = () => setTheme(root.dataset.theme === 'dark' ? 'light' : 'dark');

  // [left, top, width, height] in percent of the desktop: wide layout, then narrow layout
  const layout = { np: [[4, 5, 56, 44], [4, 3, 92, 36]], sz: [[40, 34, 52, 38], [8, 30, 86, 30]], rd: [[8, 58, 46, 32], [4, 62, 80, 26]] };
  const narrow = () => matchMedia('(max-width: 640px)').matches;
  let z = 10;

  const btn = (text, fn) => {
    const b = document.createElement('button');
    b.type = 'button'; b.className = 'btn small'; b.textContent = text; b.onclick = fn;
    return b;
  };

  const W = [...document.querySelectorAll('.win')].map(el => {
    const tb = el.querySelector('.tb'), tl = document.createElement('span');
    const w = { id: el.dataset.id, el, title: el.querySelector('.t').textContent, state: 'open', max: false, saved: null };
    tl.className = 'tl';
    [['x', 'Close'], ['m', 'Minimize to the ball'], ['z', 'Maximize or restore']].forEach(([k, label]) => {
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'dot ' + k; b.title = label; b.setAttribute('aria-label', label);
      b.onclick = e => { e.stopPropagation(); act(w, k); };
      tl.append(b);
    });
    tb.prepend(tl);
    el.addEventListener('pointerdown', () => focus(w));
    tb.addEventListener('pointerdown', e => {
      if (e.target.closest('.dot') || w.max) return;
      const dx = e.clientX - el.offsetLeft, dy = e.clientY - el.offsetTop;
      tb.setPointerCapture(e.pointerId);
      const move = ev => {
        el.style.left = Math.max(0, Math.min(area.clientWidth - el.offsetWidth, ev.clientX - dx)) + 'px';
        el.style.top = Math.max(0, Math.min(area.clientHeight - el.offsetHeight, ev.clientY - dy)) + 'px';
      };
      const up = () => { tb.removeEventListener('pointermove', move); tb.removeEventListener('pointerup', up); };
      tb.addEventListener('pointermove', move);
      tb.addEventListener('pointerup', up);
    });
    return w;
  });

  const place = (w, r) => {
    const a = area.clientWidth, h = area.clientHeight;
    Object.assign(w.el.style, { left: r[0] * a / 100 + 'px', top: r[1] * h / 100 + 'px', width: r[2] * a / 100 + 'px', height: r[3] * h / 100 + 'px' });
  };
  const focus = w => { W.forEach(o => o.el.classList.toggle('on', o === w)); w.el.style.zIndex = ++z; };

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
      const row = document.createElement('div'), name = document.createElement('span');
      row.className = 'row';
      name.textContent = w.title + (w.state === 'min' ? ' (in the ball)' : '');
      row.append(name, btn(w.state === 'min' ? 'Restore' : 'Focus', () => reopen(w)), btn('Close', () => act(w, 'x')));
      return row;
    });
    if (!rows.length) {
      const p = document.createElement('p');
      p.textContent = 'Everything is closed. Hit Reset windows.';
      rows.push(p);
    }
    list.replaceChildren(...rows);
  };

  const reset = () => {
    W.forEach(w => { w.state = 'open'; w.max = false; w.el.hidden = false; place(w, layout[w.id][narrow() ? 1 : 0]); });
    panel.hidden = true;
    focus(W[0]);
    draw();
  };

  $('#ball').onclick = () => { panel.hidden = !panel.hidden; };
  $('#pc').onclick = () => { panel.hidden = true; };
  $('#reset').onclick = reset;
  reset();
})();
