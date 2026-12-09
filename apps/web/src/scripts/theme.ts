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

export function initTheme(): void {
  const root = document.documentElement;
  const headerBtn = document.getElementById('theme-toggle-btn');
  const settingsSeg = document.getElementById('settings-theme-seg');
  const metaTheme = document.getElementById('meta-theme-color');
  const media = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;

  function getMode(): string {
    return root.getAttribute('data-theme-mode') || 'system';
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

    root.setAttribute('data-theme', nextTheme);
    root.setAttribute('data-theme-mode', mode);
    if (metaTheme) metaTheme.setAttribute('content', dark ? '#05070D' : '#DCE8FA');
    if (headerBtn) {
      headerBtn.setAttribute('aria-label', dark ? 'Switch to light theme' : 'Switch to dark theme');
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
        btn.setAttribute('aria-selected', btn.getAttribute('data-thememode') === mode ? 'true' : 'false');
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
