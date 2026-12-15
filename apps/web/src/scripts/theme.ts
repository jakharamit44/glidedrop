import { bindTablistKeyboard } from './state';

export function initScrollHeader(): void {
  const header = document.getElementById('site-header');
  if (!header) return;

  let isScrolled = false;
  let ticking = false;

  function syncHeader(): void {
    ticking = false;
    const nextScrolled = window.scrollY > 24;
    if (nextScrolled !== isScrolled) {
      isScrolled = nextScrolled;
      header?.classList.toggle('is-scrolled', isScrolled);
    }
  }

  window.addEventListener(
    'scroll',
    () => {
      if (!ticking) {
        ticking = true;
        requestAnimationFrame(syncHeader);
      }
    },
    { passive: true },
  );
  syncHeader();
}

export function initMobileNav(): void {
  const header = document.getElementById('site-header');
  const btn = document.getElementById('mobile-menu-btn');
  const drawer = document.getElementById('mobile-nav-drawer');
  if (!btn || !drawer) return;

  function setDrawerOpen(open: boolean, restoreFocus: boolean): void {
    if (!btn || !drawer) return;
    drawer.hidden = !open;
    btn.setAttribute('aria-expanded', open ? 'true' : 'false');
    if (!open && restoreFocus) {
      btn.focus();
    }
  }

  btn.addEventListener('click', () => {
    setDrawerOpen(drawer.hidden, false);
  });

  drawer.addEventListener('click', (e: MouseEvent) => {
    const target = e.target as Element | null;
    if (target?.closest('a')) {
      setDrawerOpen(false, false);
    }
  });

  document.addEventListener('keydown', (e: KeyboardEvent) => {
    if (e.key === 'Escape' && !drawer.hidden) {
      e.preventDefault();
      setDrawerOpen(false, true);
    }
  });

  document.addEventListener('click', (e: MouseEvent) => {
    if (drawer.hidden) return;
    const target = e.target as Node | null;
    if (!target) return;
    const inside = header ? header.contains(target) : drawer.contains(target) || btn.contains(target);
    if (!inside) {
      setDrawerOpen(false, false);
    }
  });

  if (window.matchMedia) {
    const desktopMq = window.matchMedia('(min-width: 861px)');
    const onViewportChange = (e: MediaQueryListEvent | MediaQueryList): void => {
      if (e.matches && !drawer.hidden) {
        setDrawerOpen(false, false);
      }
    };
    desktopMq.addEventListener?.('change', onViewportChange);
    onViewportChange(desktopMq);
  }
}

export function initTheme(): void {
  const root = document.documentElement;
  const headerBtn = document.getElementById('theme-toggle-btn');
  const settingsSeg = document.getElementById('settings-theme-seg');
  const metaTheme = document.getElementById('meta-theme-color');
  const media = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;
  let noTransTimer = 0;

  function getMode(): string {
    return root.getAttribute('data-theme-mode') || 'system';
  }

  function suppressTransitionsDuringThemeSwap(run: () => void): void {
    let styleEl = document.getElementById('gd-theme-no-transition') as HTMLStyleElement | null;
    if (!styleEl) {
      styleEl = document.createElement('style');
      styleEl.id = 'gd-theme-no-transition';
      styleEl.textContent = '*,*::before,*::after{transition:none!important}';
      document.head.appendChild(styleEl);
    }
    run();
    void getComputedStyle(root).backgroundColor;
    cancelAnimationFrame(noTransTimer);
    noTransTimer = requestAnimationFrame(() => {
      noTransTimer = requestAnimationFrame(() => {
        styleEl?.remove();
      });
    });
  }

  function notifyThemeChange(): void {
    try {
      window.dispatchEvent(
        new CustomEvent('glidedrop:ui-change', {
          detail: { themeChanged: true },
        }),
      );
    } catch {
      // Ignore CustomEvent failure on restricted environments
    }
  }

  function applyThemeMode(mode: string, silent: boolean): void {
    const prevTheme = root.getAttribute('data-theme');
    const dark = mode === 'dark' || (mode !== 'light' && Boolean(media?.matches));
    const nextTheme = dark ? 'dark' : 'light';

    const commitTheme = (): void => {
      root.setAttribute('data-theme', nextTheme);
      root.setAttribute('data-theme-mode', mode);
      if (metaTheme) metaTheme.setAttribute('content', dark ? '#05070D' : '#DCE8FA');
      if (headerBtn) {
        headerBtn.setAttribute('aria-label', dark ? 'Switch to light theme' : 'Switch to dark theme');
      }
    };

    if (!silent && nextTheme !== prevTheme) {
      suppressTransitionsDuringThemeSwap(commitTheme);
    } else {
      commitTheme();
    }

    if (!silent) {
      try {
        localStorage.setItem('glidedrop_theme_mode', mode);
      } catch {
        // Ignore storage access errors
      }
    }

    if (settingsSeg) {
      const idx = mode === 'light' ? 0 : mode === 'dark' ? 1 : 2;
      settingsSeg.style.setProperty('--idx', String(idx));
      settingsSeg.querySelectorAll<HTMLElement>('[data-thememode]').forEach((btn) => {
        const selected = btn.getAttribute('data-thememode') === mode;
        btn.setAttribute('aria-selected', selected ? 'true' : 'false');
        btn.setAttribute('tabindex', selected ? '0' : '-1');
      });
    }

    if (!silent && nextTheme !== prevTheme) {
      notifyThemeChange();
    }
  }

  headerBtn?.addEventListener('click', () => {
    const isDark = root.getAttribute('data-theme') === 'dark';
    applyThemeMode(isDark ? 'light' : 'dark', false);
  });

  if (settingsSeg) {
    settingsSeg.querySelectorAll<HTMLElement>('[data-thememode]').forEach((btn) => {
      btn.addEventListener('click', () => {
        applyThemeMode(btn.getAttribute('data-thememode') || 'system', false);
      });
    });
    bindTablistKeyboard(settingsSeg, '[data-thememode]');
  }

  media?.addEventListener?.('change', () => {
    if (getMode() === 'system') applyThemeMode('system', false);
  });

  applyThemeMode(getMode(), true);
}
