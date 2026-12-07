import { LiquidGlass, type LiquidGlassInstance } from '../vendor/liquidglass.js';

type BackdropVariant = 'hero' | 'downloads';

export function initLiquidGlass(): void {
  const heroRoot = document.getElementById('hero-lg-root');
  const heroCanvas = document.getElementById('hero-lg-bg') as HTMLCanvasElement | null;
  const stageShell = document.getElementById('hero-stage-shell');
  const stageDock = document.getElementById('stage-dock');
  const heroLens = document.getElementById('hero-lg-lens');

  const dlRoot = document.getElementById('downloads-lg-root');
  const dlCanvas = document.getElementById('downloads-lg-bg') as HTMLCanvasElement | null;
  const dlCard = document.getElementById('downloads-hub-glass');

  const prefersReducedMotion = Boolean(
    window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches,
  );
  let heroGlass: LiquidGlassInstance | null = null;
  let downloadsGlass: LiquidGlassInstance | null = null;
  let downloadsInitStarted = false;

  const canvasCache: Record<BackdropVariant, { w: number; h: number; dark: boolean | null }> = {
    hero: { w: 0, h: 0, dark: null },
    downloads: { w: 0, h: 0, dark: null },
  };

  function isDarkTheme(): boolean {
    return document.documentElement.getAttribute('data-theme') === 'dark';
  }

  function drawAuroraCanvas(
    canvas: HTMLCanvasElement | null,
    container: HTMLElement | null,
    dark: boolean,
    variant: BackdropVariant,
    force: boolean,
  ): boolean {
    if (!canvas || !container) return false;
    const w = Math.max(1, Math.round(container.clientWidth));
    const h = Math.max(1, Math.round(container.clientHeight));
    const prev = canvasCache[variant];

    if (!force && prev.dark === dark && Math.abs(prev.w - w) <= 2 && Math.abs(prev.h - h) <= 2) {
      return false;
    }

    prev.w = w;
    prev.h = h;
    prev.dark = dark;

    // Soft radial gradients look identical at 1.5x DPR while slashing pixel fill cost on HiDPI displays
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    const targetW = Math.round(w * dpr);
    const targetH = Math.round(h * dpr);
    if (canvas.width !== targetW || canvas.height !== targetH) {
      canvas.width = targetW;
      canvas.height = targetH;
    }

    const ctx = canvas.getContext('2d');
    if (!ctx) return false;

    ctx.save();
    ctx.scale(dpr, dpr);
    ctx.clearRect(0, 0, w, h);

    const fadeRadius = Math.min(w, h) * 0.52;
    const solidBg = ctx.createLinearGradient(0, 0, 0, h);
    if (dark) {
      solidBg.addColorStop(0, '#080D1C');
      solidBg.addColorStop(0.5, '#060A15');
      solidBg.addColorStop(1, '#05070D');
    } else {
      solidBg.addColorStop(0, '#E4EEFC');
      solidBg.addColorStop(0.5, '#DCE8FA');
      solidBg.addColorStop(1, '#D8E5F8');
    }
    ctx.fillStyle = solidBg;
    ctx.fillRect(0, 0, w, h);

    const baseGrad = ctx.createRadialGradient(w * 0.5, h * 0.5, 0, w * 0.5, h * 0.5, Math.max(w, h) * 0.52);
    if (dark) {
      baseGrad.addColorStop(0, 'rgba(12, 22, 52, 0.72)');
      baseGrad.addColorStop(0.6, 'rgba(8, 14, 34, 0.36)');
      baseGrad.addColorStop(1, 'rgba(5, 7, 13, 0)');
    } else {
      baseGrad.addColorStop(0, 'rgba(235, 243, 255, 0.65)');
      baseGrad.addColorStop(0.6, 'rgba(220, 234, 252, 0.28)');
      baseGrad.addColorStop(1, 'rgba(220, 232, 250, 0)');
    }
    ctx.fillStyle = baseGrad;
    ctx.fillRect(0, 0, w, h);

    const orbs: Array<[number, number, number, string]> =
      variant === 'hero'
        ? dark
          ? [
              [0.24, 0.38, 0.36, 'rgba(10, 132, 255, 0.42)'],
              [0.76, 0.40, 0.34, 'rgba(191, 90, 242, 0.36)'],
              [0.36, 0.72, 0.34, 'rgba(64, 200, 224, 0.30)'],
              [0.72, 0.72, 0.32, 'rgba(94, 92, 230, 0.30)'],
            ]
          : [
              [0.24, 0.38, 0.38, 'rgba(42, 148, 255, 0.42)'],
              [0.76, 0.38, 0.34, 'rgba(175, 82, 222, 0.30)'],
              [0.36, 0.72, 0.36, 'rgba(38, 204, 220, 0.36)'],
              [0.72, 0.72, 0.32, 'rgba(255, 118, 174, 0.26)'],
            ]
        : dark
          ? [
              [0.28, 0.44, 0.36, 'rgba(10, 132, 255, 0.38)'],
              [0.74, 0.58, 0.34, 'rgba(64, 200, 224, 0.30)'],
              [0.52, 0.32, 0.30, 'rgba(191, 90, 242, 0.26)'],
            ]
          : [
              [0.28, 0.42, 0.38, 'rgba(54, 156, 255, 0.38)'],
              [0.74, 0.58, 0.34, 'rgba(40, 205, 220, 0.30)'],
              [0.52, 0.32, 0.30, 'rgba(175, 82, 222, 0.24)'],
            ];

    const orbBase = Math.max(fadeRadius * 1.45, Math.min(w, h) * 0.55);
    for (const [rx, ry, rr, color] of orbs) {
      const cx = rx * w;
      const cy = ry * h;
      const radius = rr * orbBase * 1.8;
      const rg = ctx.createRadialGradient(cx, cy, 0, cx, cy, radius);
      rg.addColorStop(0, color);
      rg.addColorStop(1, 'rgba(0, 0, 0, 0)');
      ctx.fillStyle = rg;
      ctx.fillRect(0, 0, w, h);
    }

    const highlight = ctx.createRadialGradient(w * 0.5, h * 0.52, 0, w * 0.5, h * 0.52, Math.min(w, h) * 0.48);
    highlight.addColorStop(0, dark ? 'rgba(90, 165, 255, 0.14)' : 'rgba(255, 255, 255, 0.42)');
    highlight.addColorStop(1, 'rgba(0, 0, 0, 0)');
    ctx.fillStyle = highlight;
    ctx.fillRect(0, 0, w, h);

    ctx.restore();
    return true;
  }

  function applyThemeConfigs(dark: boolean, target: BackdropVariant | 'all'): void {
    const mobile = window.innerWidth <= 520;

    if (target === 'hero' || target === 'all') {
      const stageCfg = {
        cornerRadius: mobile ? 22 : 30,
        zRadius: 28,
        blurAmount: 0.32,
        refraction: 0.56,
        chromAberration: 0.045,
        fresnel: dark ? 0.52 : 0.88,
        edgeHighlight: dark ? 0.10 : 0.22,
        specular: dark ? 0.14 : 0.20,
        shadowOpacity: dark ? 0.45 : 0.16,
        tintStrength: dark ? 0.12 : 0.04,
        brightness: dark ? -0.10 : 0.14,
      };
      const dockCfg = {
        cornerRadius: 999,
        zRadius: 24,
        blurAmount: 0.24,
        refraction: 0.72,
        chromAberration: 0.065,
        fresnel: dark ? 0.60 : 0.92,
        edgeHighlight: dark ? 0.12 : 0.24,
        specular: dark ? 0.18 : 0.24,
        shadowOpacity: dark ? 0.48 : 0.18,
        tintStrength: dark ? 0.12 : 0.04,
        brightness: dark ? -0.06 : 0.16,
      };
      const lensCfg = {
        floating: !prefersReducedMotion,
        cornerRadius: 999,
        zRadius: 22,
        blurAmount: 0.16,
        refraction: 0.78,
        chromAberration: 0.08,
        fresnel: dark ? 0.65 : 1.0,
        edgeHighlight: dark ? 0.14 : 0.26,
        specular: dark ? 0.20 : 0.26,
        shadowOpacity: dark ? 0.48 : 0.18,
        tintStrength: dark ? 0.10 : 0.04,
        brightness: dark ? -0.04 : 0.16,
      };

      if (stageShell) stageShell.dataset.config = JSON.stringify(stageCfg);
      if (stageDock) stageDock.dataset.config = JSON.stringify(dockCfg);
      if (heroLens) heroLens.dataset.config = JSON.stringify(lensCfg);
    }

    if (target === 'downloads' || target === 'all') {
      const dlCfg = {
        cornerRadius: mobile ? 22 : 28,
        zRadius: 26,
        blurAmount: 0.32,
        refraction: 0.54,
        chromAberration: 0.04,
        fresnel: dark ? 0.50 : 0.86,
        edgeHighlight: dark ? 0.10 : 0.22,
        specular: dark ? 0.14 : 0.18,
        shadowOpacity: dark ? 0.44 : 0.16,
        tintStrength: dark ? 0.12 : 0.04,
        brightness: dark ? -0.10 : 0.14,
      };
      if (dlCard) dlCard.dataset.config = JSON.stringify(dlCfg);
    }
  }

  async function initHeroGlass(): Promise<void> {
    const dark = isDarkTheme();
    applyThemeConfigs(dark, 'hero');
    drawAuroraCanvas(heroCanvas, heroRoot, dark, 'hero', true);
    try {
      if (heroRoot && stageShell && stageDock && heroLens) {
        heroGlass = await LiquidGlass.init({
          root: heroRoot,
          glassElements: [stageShell, stageDock, heroLens],
        });
        stageShell.classList.add('lg-webgl-ready');
        stageDock.classList.add('lg-webgl-ready');
        heroLens.classList.add('lg-webgl-ready');
      }
    } catch {
      // Keep CSS backdrop-filter fallback active if WebGL is unavailable
    }
  }

  async function initDownloadsGlass(): Promise<void> {
    if (downloadsInitStarted) return;
    downloadsInitStarted = true;
    const dark = isDarkTheme();
    applyThemeConfigs(dark, 'downloads');
    drawAuroraCanvas(dlCanvas, dlRoot, dark, 'downloads', true);
    try {
      if (dlRoot && dlCard) {
        downloadsGlass = await LiquidGlass.init({
          root: dlRoot,
          glassElements: [dlCard],
        });
        dlCard.classList.add('lg-webgl-ready');
      }
    } catch {
      // Keep CSS backdrop-filter fallback active if WebGL is unavailable
    }
  }

  function setupDownloadsLazyInit(): void {
    if (!dlRoot) return;
    if ('IntersectionObserver' in window) {
      const io = new IntersectionObserver(
        (entries) => {
          for (const entry of entries) {
            if (entry.isIntersecting) {
              io.disconnect();
              void initDownloadsGlass();
              break;
            }
          }
        },
        { rootMargin: '320px 0px' },
      );
      io.observe(dlRoot);
    } else {
      void initDownloadsGlass();
    }
  }

  function bootGlass(): void {
    void initHeroGlass();
    setupDownloadsLazyInit();
  }

  if (document.fonts && document.fonts.ready) {
    document.fonts.ready.then(() => {
      requestAnimationFrame(bootGlass);
    });
  } else {
    requestAnimationFrame(bootGlass);
  }

  window.addEventListener('glidedrop:ui-change', (ev: Event) => {
    const customEv = ev as CustomEvent<{ themeChanged?: boolean }>;
    if (!customEv.detail?.themeChanged) return;
    requestAnimationFrame(() => {
      const dark = isDarkTheme();
      applyThemeConfigs(dark, 'all');
      if (heroCanvas && heroRoot) {
        drawAuroraCanvas(heroCanvas, heroRoot, dark, 'hero', true);
        heroGlass?.markChanged();
      }
      if (downloadsInitStarted && dlCanvas && dlRoot) {
        drawAuroraCanvas(dlCanvas, dlRoot, dark, 'downloads', true);
        downloadsGlass?.markChanged(dlCanvas);
      }
    });
  });

  if ('ResizeObserver' in window) {
    let heroResizeTimer: ReturnType<typeof setTimeout> | undefined;
    let dlResizeTimer: ReturnType<typeof setTimeout> | undefined;

    if (heroRoot) {
      const heroRo = new ResizeObserver(() => {
        clearTimeout(heroResizeTimer);
        heroResizeTimer = setTimeout(() => {
          const dark = isDarkTheme();
          applyThemeConfigs(dark, 'hero');
          if (drawAuroraCanvas(heroCanvas, heroRoot, dark, 'hero', false)) {
            heroGlass?.markChanged(heroCanvas);
          }
        }, 260);
      });
      heroRo.observe(heroRoot);
    }

    if (dlRoot) {
      const dlRo = new ResizeObserver(() => {
        if (!downloadsInitStarted) return;
        clearTimeout(dlResizeTimer);
        dlResizeTimer = setTimeout(() => {
          const dark = isDarkTheme();
          applyThemeConfigs(dark, 'downloads');
          if (drawAuroraCanvas(dlCanvas, dlRoot, dark, 'downloads', false)) {
            downloadsGlass?.markChanged(dlCanvas);
          }
        }, 260);
      });
      dlRo.observe(dlRoot);
    }
  }
}
