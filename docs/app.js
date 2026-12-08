(() => {
  const html = document.documentElement;
  const themeBtn = document.getElementById("theme-toggle");
  const desktop = document.getElementById("sim-desktop");
  const statusEl = document.getElementById("sim-status");
  const ball = document.getElementById("sim-ball");
  const ballBadge = document.getElementById("sim-ball-badge");
  const ballPanel = document.getElementById("sim-ball-panel");
  const panelClose = document.getElementById("sim-panel-close");
  const appsList = document.getElementById("sim-apps-list");
  const resetBtn = document.getElementById("sim-reset");

  if (themeBtn) {
    themeBtn.addEventListener("click", () => {
      const next = html.getAttribute("data-theme") === "dark" ? "light" : "dark";
      html.setAttribute("data-theme", next);
      themeBtn.textContent = next === "dark" ? "Light Theme" : "Dark Theme";
    });
  }

  if (!desktop || !ball || !ballPanel || !appsList) return;

  const windowElements = Array.from(desktop.querySelectorAll(".sim-window"));
  const state = new Map();
  let zTop = 20;

  function saveDefaults() {
    windowElements.forEach((el, idx) => {
      const id = el.dataset.win;
      const defaultRect = {
        left: el.style.left,
        top: el.style.top,
        width: el.style.width,
        height: el.style.height,
      };
      state.set(id, {
        id,
        title: el.querySelector(".sim-title")?.textContent || id,
        el,
        defaultRect,
        savedRect: { ...defaultRect },
        minimized: false,
        maximized: false,
        closed: false,
        focused: idx === 0,
      });
    });
  }

  function focusWin(id) {
    zTop += 1;
    state.forEach((w) => {
      w.focused = w.id === id;
      w.el.classList.toggle("focused", w.focused);
      if (w.focused) {
        w.el.style.zIndex = String(zTop);
      }
    });
    renderUI();
  }

  function toggleMaximize(id) {
    const w = state.get(id);
    if (!w || w.closed) return;
    if (!w.maximized) {
      w.savedRect = {
        left: w.el.style.left,
        top: w.el.style.top,
        width: w.el.style.width,
        height: w.el.style.height,
      };
      const isFixed = id === "7z";
      if (isFixed) {
        w.el.style.width = "390px";
        w.el.style.height = "260px";
        w.el.style.left = "24px";
        w.el.style.top = "18px";
      } else {
        w.el.style.left = "10px";
        w.el.style.top = "10px";
        w.el.style.width = "calc(100% - 20px)";
        w.el.style.height = "calc(100% - 20px)";
      }
      w.maximized = true;
    } else {
      Object.assign(w.el.style, w.savedRect);
      w.maximized = false;
    }
    focusWin(id);
  }

  function minimizeWin(id) {
    const w = state.get(id);
    if (!w || w.closed) return;
    w.minimized = true;
    w.focused = false;
    w.el.style.display = "none";
    renderUI();
  }

  function restoreWin(id) {
    const w = state.get(id);
    if (!w) return;
    w.closed = false;
    w.minimized = false;
    w.el.style.display = "flex";
    ballPanel.hidden = true;
    focusWin(id);
  }

  function closeWin(id) {
    const w = state.get(id);
    if (!w) return;
    w.closed = true;
    w.minimized = false;
    w.el.style.display = "none";
    renderUI();
  }

  function renderUI() {
    let openCount = 0;
    let minCount = 0;
    appsList.innerHTML = "";

    state.forEach((w) => {
      if (!w.closed) {
        if (w.minimized) minCount += 1;
        else openCount += 1;

        const row = document.createElement("div");
        row.className = "sim-app-row";
        const label = document.createElement("span");
        label.textContent = `${w.title} (${w.minimized ? "Minimized" : "Running"})`;

        const btns = document.createElement("div");
        btns.style.display = "flex";
        btns.style.gap = "6px";

        const restoreBtn = document.createElement("button");
        restoreBtn.type = "button";
        restoreBtn.className = "btn-chip";
        restoreBtn.textContent = w.minimized ? "Restore" : "Focus";
        restoreBtn.addEventListener("click", () => restoreWin(w.id));

        const closeRowBtn = document.createElement("button");
        closeRowBtn.type = "button";
        closeRowBtn.className = "btn-chip";
        closeRowBtn.textContent = "Close";
        closeRowBtn.addEventListener("click", () => closeWin(w.id));

        btns.appendChild(restoreBtn);
        btns.appendChild(closeRowBtn);
        row.appendChild(label);
        row.appendChild(btns);
        appsList.appendChild(row);
      }
    });

    if (appsList.children.length === 0) {
      const empty = document.createElement("p");
      empty.className = "small";
      empty.textContent = "All demo windows closed. Click Reset Windows above to reopen.";
      appsList.appendChild(empty);
    }

    if (statusEl) {
      statusEl.textContent = `${openCount} open • ${minCount} minimized • Balanced 6 GB RAM`;
    }
    if (ballBadge) {
      ballBadge.hidden = minCount === 0;
      ballBadge.textContent = String(minCount);
    }
  }

  windowElements.forEach((el) => {
    const id = el.dataset.win;
    el.addEventListener("mousedown", () => focusWin(id));
    el.querySelectorAll("[data-action]").forEach((btn) => {
      btn.addEventListener("click", (e) => {
        e.stopPropagation();
        const act = btn.getAttribute("data-action");
        if (act === "close") closeWin(id);
        if (act === "minimize") minimizeWin(id);
        if (act === "maximize") toggleMaximize(id);
      });
    });

    const titlebar = el.querySelector(".sim-titlebar");
    if (titlebar) {
      let dragging = false;
      let startX = 0;
      let startY = 0;
      let baseLeft = 0;
      let baseTop = 0;

      titlebar.addEventListener("pointerdown", (e) => {
        if (e.target.closest(".tl")) return;
        const w = state.get(id);
        if (!w || w.maximized) return;
        dragging = true;
        startX = e.clientX;
        startY = e.clientY;
        baseLeft = el.offsetLeft;
        baseTop = el.offsetTop;
        titlebar.setPointerCapture(e.pointerId);
        focusWin(id);
      });

      titlebar.addEventListener("pointermove", (e) => {
        if (!dragging) return;
        const maxX = Math.max(0, desktop.clientWidth - el.offsetWidth);
        const maxY = Math.max(0, desktop.clientHeight - el.offsetHeight);
        const nextL = Math.max(0, Math.min(maxX, baseLeft + (e.clientX - startX)));
        const nextT = Math.max(0, Math.min(maxY, baseTop + (e.clientY - startY)));
        el.style.left = `${nextL}px`;
        el.style.top = `${nextT}px`;
      });

      titlebar.addEventListener("pointerup", () => {
        dragging = false;
      });
    }
  });

  ball.addEventListener("click", () => {
    ballPanel.hidden = !ballPanel.hidden;
  });

  if (panelClose) {
    panelClose.addEventListener("click", () => {
      ballPanel.hidden = true;
    });
  }

  if (resetBtn) {
    resetBtn.addEventListener("click", () => {
      state.forEach((w) => {
        w.closed = false;
        w.minimized = false;
        w.maximized = false;
        Object.assign(w.el.style, w.defaultRect);
        w.el.style.display = "flex";
      });
      ballPanel.hidden = true;
      focusWin("npp");
    });
  }

  saveDefaults();
  renderUI();
})();
