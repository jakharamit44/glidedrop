import { bindTablistKeyboard } from './state';

type StageTabKey = 'send' | 'receive' | 'history' | 'settings';

export function initHeroStage(): void {
  const dock = document.getElementById('stage-dock');
  if (!dock) return;

  const tabs = dock.querySelectorAll<HTMLElement>('[data-stage-tab]');
  const subtitleEl = document.getElementById('stage-subtitle');
  const subtitles: Record<StageTabKey, string> = {
    send: '5 GHz P2P · Ready to share',
    receive: 'BLE Discovery · Listening nearby',
    history: 'Encrypted local transfer log',
    settings: 'Preferences · Live page preview',
  };
  const panels: Record<StageTabKey, HTMLElement | null> = {
    send: document.getElementById('stage-panel-send'),
    receive: document.getElementById('stage-panel-receive'),
    history: document.getElementById('stage-panel-history'),
    settings: document.getElementById('stage-panel-settings'),
  };

  let activeKey: StageTabKey = 'send';

  function syncTabAttributes(activeTab: HTMLElement): void {
    tabs.forEach((t) => {
      const selected = t === activeTab;
      t.setAttribute('aria-selected', selected ? 'true' : 'false');
      t.setAttribute('tabindex', selected ? '0' : '-1');
    });
  }

  function activateTab(tab: HTMLElement): void {
    const key = tab.getAttribute('data-stage-tab') as StageTabKey | null;
    const idx = parseInt(tab.getAttribute('data-idx') || '0', 10);
    if (!key || !(key in panels) || key === activeKey) return;

    const outgoingPanel = panels[activeKey];
    const incomingPanel = panels[key];

    dock?.style.setProperty('--tab-idx', String(idx));
    syncTabAttributes(tab);

    if (outgoingPanel) {
      outgoingPanel.classList.remove('is-active');
      outgoingPanel.setAttribute('aria-hidden', 'true');
      outgoingPanel.setAttribute('inert', '');
    }

    if (incomingPanel) {
      incomingPanel.classList.add('is-active');
      incomingPanel.setAttribute('aria-hidden', 'false');
      incomingPanel.removeAttribute('inert');
    }

    if (subtitleEl && subtitles[key]) {
      subtitleEl.textContent = subtitles[key];
    }

    activeKey = key;
  }

  if (tabs[0]) syncTabAttributes(tabs[0]);
  tabs.forEach((tab) => {
    tab.addEventListener('click', () => activateTab(tab));
  });
  bindTablistKeyboard(dock, '[data-stage-tab]');

  const catTiles = document.querySelectorAll<HTMLElement>('.cat-tile[data-cat]');
  const note = document.getElementById('stage-selection-note');
  catTiles.forEach((tile) => {
    tile.setAttribute('aria-pressed', tile.classList.contains('is-picked') ? 'true' : 'false');
    tile.addEventListener('click', () => {
      catTiles.forEach((t) => {
        const picked = t === tile;
        t.classList.toggle('is-picked', picked);
        t.setAttribute('aria-pressed', picked ? 'true' : 'false');
      });
      if (note) {
        note.textContent = `Selected queue: ${tile.getAttribute('data-cat') || ''}`;
      }
    });
  });

  const approvalSeg = document.getElementById('approval-seg');
  const approvalCopy = document.getElementById('approval-copy');
  if (approvalSeg) {
    const approvalBtns = approvalSeg.querySelectorAll<HTMLElement>('[data-approval]');
    const syncApprovalTabs = (selectedBtn: HTMLElement): void => {
      approvalBtns.forEach((b) => {
        const selected = b === selectedBtn;
        b.setAttribute('aria-checked', selected ? 'true' : 'false');
        b.setAttribute('tabindex', selected ? '0' : '-1');
      });
    };
    if (approvalBtns[0]) syncApprovalTabs(approvalBtns[0]);
    approvalBtns.forEach((btn, index) => {
      btn.addEventListener('click', () => {
        const mode = btn.getAttribute('data-approval');
        approvalSeg.style.setProperty('--idx', String(index));
        syncApprovalTabs(btn);
        if (approvalCopy) {
          approvalCopy.textContent = mode === 'auto'
            ? 'Verified peers save directly to Downloads/GlideDrop.'
            : 'Ask before saving incoming files to Downloads/GlideDrop.';
        }
      });
    });
    bindTablistKeyboard(approvalSeg, '[data-approval]');
  }

  const hFilterBtns = document.querySelectorAll<HTMLElement>('[data-hfilter]');
  const hSearch = document.getElementById('history-search') as HTMLInputElement | null;
  const hRows = Array.from(document.querySelectorAll<HTMLElement>('#history-list .transfer-row')).map((row) => ({
    el: row,
    dir: row.getAttribute('data-dir') || '',
    hay: `${row.getAttribute('data-search') || ''} ${row.textContent || ''}`.toLowerCase(),
  }));
  const hEmpty = document.getElementById('history-empty');
  const hClearBtn = document.getElementById('history-clear-btn');
  let activeFilter = 'all';

  function filterHistory(): void {
    const q = hSearch ? hSearch.value.trim().toLowerCase() : '';
    let visible = 0;
    for (const item of hRows) {
      const show = (activeFilter === 'all' || item.dir === activeFilter) && (!q || item.hay.includes(q));
      item.el.hidden = !show;
      if (show) visible += 1;
    }
    if (hEmpty) hEmpty.hidden = visible > 0;
  }

  hFilterBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      activeFilter = btn.getAttribute('data-hfilter') || 'all';
      hFilterBtns.forEach((b) => {
        b.setAttribute('aria-pressed', b === btn ? 'true' : 'false');
      });
      filterHistory();
    });
  });
  hSearch?.addEventListener('input', filterHistory);
  hClearBtn?.addEventListener('click', () => {
    activeFilter = 'all';
    if (hSearch) hSearch.value = '';
    hFilterBtns.forEach((b) => {
      b.setAttribute('aria-pressed', b.getAttribute('data-hfilter') === 'all' ? 'true' : 'false');
    });
    filterHistory();
    hSearch?.focus();
  });

  document.querySelectorAll<HTMLElement>('.cupertino-switch').forEach((sw) => {
    sw.addEventListener('click', () => {
      const checked = sw.getAttribute('aria-checked') === 'true';
      sw.setAttribute('aria-checked', checked ? 'false' : 'true');
    });
  });

  const receivePanel = panels.receive;
  if (receivePanel) {
    let inView = true;
    const syncRadarPaused = (): void => {
      const paused = !inView || document.visibilityState === 'hidden';
      if (paused) {
        receivePanel.dataset.paused = 'true';
      } else {
        delete receivePanel.dataset.paused;
      }
    };
    if (typeof IntersectionObserver !== 'undefined') {
      const observer = new IntersectionObserver((entries) => {
        inView = entries.some((entry) => entry.isIntersecting);
        syncRadarPaused();
      });
      observer.observe(receivePanel);
    }
    document.addEventListener('visibilitychange', syncRadarPaused);
    syncRadarPaused();
  }
}
