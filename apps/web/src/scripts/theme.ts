import { bindTablistKeyboard } from './state';
import { normalizeThemeMode } from './receive-security';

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
  const main = document.querySelector('main');
  const footer = document.querySelector('footer');
  const btn = document.getElementById('mobile-menu-btn');
  const drawer = document.getElementById('mobile-nav-drawer');
  if (!btn || !drawer) return;

  function setDrawerOpen(open: boolean, restoreFocus: boolean): void {
    if (!btn || !drawer) return;
    drawer.hidden = !open;
    btn.setAttribute('aria-expanded', open ? 'true' : 'false');
    btn.setAttribute('aria-label', open ? 'Close navigation menu' : 'Open navigation menu');
    if (main) {
      main.inert = open;
    }
    if (footer) {
      footer.inert = open;
    }
    if (open) {
      const firstLink = drawer.querySelector<HTMLElement>('.mobile-nav-link');
      firstLink?.focus();
    } else if (restoreFocus) {
      btn.focus();
    }
  }

  btn.addEventListener('click', () => {
    setDrawerOpen(drawer.hidden, true);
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

let noTransTimer = 0;

function suppressTransitionsDuringThemeSwap(run: () => void): void {
  const root = document.documentElement;
  root.classList.add('gd-no-transition');
  run();
  void getComputedStyle(root).backgroundColor;
  cancelAnimationFrame(noTransTimer);
  noTransTimer = requestAnimationFrame(() => {
    noTransTimer = requestAnimationFrame(() => {
      root.classList.remove('gd-no-transition');
    });
  });
}

function syncMetaThemeColor(dark: boolean, crystal: boolean): void {
  const metaTheme = document.getElementById('meta-theme-color');
  if (!metaTheme) return;
  const color = dark ? (crystal ? '#04070F' : '#060911') : (crystal ? '#EDF4FC' : '#EDF3FB');
  metaTheme.setAttribute('content', color);
}

export function initTheme(): void {
  const root = document.documentElement;
  const headerBtn = document.getElementById('theme-toggle-btn');
  const settingsSeg = document.getElementById('settings-theme-seg');
  const media = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;

  function getMode(): 'light' | 'dark' | 'system' {
    return normalizeThemeMode(root.getAttribute('data-theme-mode'));
  }

  function applyThemeMode(rawMode: string, silent: boolean): void {
    const mode = normalizeThemeMode(rawMode);
    const prevTheme = root.getAttribute('data-theme');
    const dark = mode === 'dark' || (mode !== 'light' && Boolean(media?.matches));
    const nextTheme = dark ? 'dark' : 'light';

    const commitTheme = (): void => {
      root.setAttribute('data-theme', nextTheme);
      root.setAttribute('data-theme-mode', mode);
      syncMetaThemeColor(dark, root.dataset.glassStyle === 'crystal');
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
        btn.setAttribute('aria-checked', selected ? 'true' : 'false');
        btn.setAttribute('tabindex', selected ? '0' : '-1');
      });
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

type GlassStyle = 'frosted' | 'crystal';

function formatGlassReadout(value: number): string {
  const pct = Math.max(0, Math.min(100, Math.round(value)));
  if (pct === 0) return 'Off · 0%';
  if (pct < 50) return `Subtle · ${pct}%`;
  if (pct < 90) return `Balanced · ${pct}%`;
  return `Maximum · ${pct}%`;
}

export function initGlassStyle(): void {
  const root = document.documentElement;
  const glassSeg = document.getElementById('settings-glass-seg');
  const slider = document.getElementById('glass-intensity-slider') as HTMLInputElement | null;
  const sliderWrap = slider?.closest<HTMLElement>('.glass-slider-wrap') ?? null;
  const readout = document.getElementById('glass-intensity-readout');

  function getStyle(): GlassStyle {
    return root.dataset.glassStyle === 'crystal' ? 'crystal' : 'frosted';
  }

  function applyIntensity(raw: number): void {
    const pct = Math.max(0, Math.min(100, Math.round(raw)));
    const ratio = pct / 100;
    const label = formatGlassReadout(pct);

    if (slider) {
      slider.value = String(pct);
      slider.setAttribute('aria-valuetext', label);
    }
    if (sliderWrap) {
      sliderWrap.style.setProperty('--slider-ratio', String(ratio));
    }
    if (readout) {
      readout.textContent = label;
    }

    if (pct === 0) {
      root.dataset.glassOff = 'true';
    } else {
      delete root.dataset.glassOff;
    }

    const isCrystal = getStyle() === 'crystal';
    if (pct === 0) {
      root.style.setProperty('--glass-blur', '0px');
      root.style.setProperty('--glass-saturate', '100%');
      root.style.setProperty('--glass-contrast', '1');
    } else if (isCrystal) {
      root.style.setProperty('--glass-blur', `${(ratio * 8).toFixed(2)}px`);
      root.style.setProperty('--glass-saturate', `${Math.round(115 + ratio * 126)}%`);
      root.style.setProperty('--glass-contrast', (1 + ratio * 0.08).toFixed(3));
    } else {
      root.style.setProperty('--glass-blur', `${(ratio * 29.33).toFixed(2)}px`);
      root.style.setProperty('--glass-saturate', `${Math.round(100 + ratio * 106)}%`);
      root.style.setProperty('--glass-contrast', '1');
    }
  }

  function applyGlassStyle(next: GlassStyle, silent: boolean): void {
    const prev = getStyle();
    const commit = (): void => {
      root.dataset.glassStyle = next;
      syncMetaThemeColor(root.getAttribute('data-theme') === 'dark', next === 'crystal');
    };

    if (!silent && next !== prev) {
      suppressTransitionsDuringThemeSwap(commit);
    } else {
      commit();
    }

    if (!silent) {
      try {
        localStorage.setItem('glidedrop_glass_style', next);
      } catch {
        // Ignore storage access errors
      }
    }

    if (glassSeg) {
      const idx = next === 'crystal' ? 1 : 0;
      glassSeg.style.setProperty('--idx', String(idx));
      glassSeg.querySelectorAll<HTMLElement>('[data-glassstyle]').forEach((btn) => {
        const selected = btn.getAttribute('data-glassstyle') === next;
        btn.setAttribute('aria-checked', selected ? 'true' : 'false');
        btn.setAttribute('tabindex', selected ? '0' : '-1');
      });
    }

    if (slider) {
      const current = Number(slider.value);
      const nextVal = !silent && next === 'crystal' && current <= 2 ? 75 : current;
      applyIntensity(Number.isFinite(nextVal) ? nextVal : 75);
    } else {
      root.style.removeProperty('--glass-blur');
      root.style.removeProperty('--glass-saturate');
      root.style.removeProperty('--glass-contrast');
    }
  }

  if (glassSeg) {
    glassSeg.querySelectorAll<HTMLElement>('[data-glassstyle]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const chosen: GlassStyle = btn.getAttribute('data-glassstyle') === 'crystal' ? 'crystal' : 'frosted';
        applyGlassStyle(chosen, false);
      });
    });
    bindTablistKeyboard(glassSeg, '[data-glassstyle]');
  }

  if (slider) {
    slider.addEventListener('input', () => {
      const v = Number(slider.value);
      applyIntensity(Number.isFinite(v) ? v : 75);
    });
  }

  applyGlassStyle(getStyle(), true);
}
