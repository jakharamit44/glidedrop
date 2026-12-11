type BackdropVariant = 'hero' | 'downloads';

const AURORA_SCALE = 0.5;
const MAX_CANVAS_WIDTH = 720;
const DRAG_MARGIN_PX = 10;

export function initLiquidGlass(): void {
  const heroRoot = document.getElementById('hero-lg-root');
  const heroCanvas = document.getElementById('hero-lg-bg') as HTMLCanvasElement | null;
  const heroLens = document.getElementById('hero-lg-lens');

  const dlRoot = document.getElementById('downloads-lg-root');
  const dlCanvas = document.getElementById('downloads-lg-bg') as HTMLCanvasElement | null;

  let downloadsDrawn = false;

  const canvasCache: Record<BackdropVariant, { w: number; h: number; dark: boolean | null }> = {
    hero: { w: 0, h: 0, dark: null },
    downloads: { w: 0, h: 0, dark: null },
  };

  function isDarkTheme(): boolean {
    return document.documentElement.getAttribute('data-theme') === 'dark';
  }

  function drawAuroraCanvas(
    canvas: HTMLCanvasElement | null,
    cssW: number,
    cssH: number,
    dark: boolean,
    variant: BackdropVariant,
    force: boolean,
  ): void {
    if (!canvas || cssW <= 0 || cssH <= 0) return;
    const w = Math.max(1, Math.round(cssW));
    const h = Math.max(1, Math.round(cssH));
    const prev = canvasCache[variant];

    if (
      !force &&
      prev.dark === dark &&
      Math.abs(prev.w - w) <= 8 &&
      Math.abs(prev.h - h) <= 48
    ) {
      return;
    }

    prev.w = w;
    prev.h = h;
    prev.dark = dark;

    // Soft radial gradients scale cleanly from half-resolution offscreen pixels
    const scale = Math.min(AURORA_SCALE, MAX_CANVAS_WIDTH / w);
    const targetW = Math.max(1, Math.round(w * scale));
    const targetH = Math.max(1, Math.round(h * scale));
    if (canvas.width !== targetW || canvas.height !== targetH) {
      canvas.width = targetW;
      canvas.height = targetH;
    }

    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    ctx.save();
    ctx.scale(scale, scale);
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
  }

  function initDraggableLens(root: HTMLElement | null, pill: HTMLElement | null): void {
    if (!root || !pill) return;

    let dragging = false;
    let activePointerId = -1;
    let startX = 0;
    let startY = 0;
    let tx = 0;
    let ty = 0;
    let startTx = 0;
    let startTy = 0;
    let minTx = 0;
    let maxTx = 0;
    let minTy = 0;
    let maxTy = 0;

    pill.addEventListener('pointerdown', (e: PointerEvent) => {
      if (e.pointerType === 'mouse' && e.button !== 0) return;

      const rootRect = root.getBoundingClientRect();
      const pillRect = pill.getBoundingClientRect();
      const baseLeft = pillRect.left - tx;
      const baseTop = pillRect.top - ty;

      minTx = rootRect.left + DRAG_MARGIN_PX - baseLeft;
      maxTx = Math.max(minTx, rootRect.right - DRAG_MARGIN_PX - pillRect.width - baseLeft);
      minTy = rootRect.top + DRAG_MARGIN_PX - baseTop;
      maxTy = Math.max(minTy, rootRect.bottom - DRAG_MARGIN_PX - pillRect.height - baseTop);

      dragging = true;
      activePointerId = e.pointerId;
      startX = e.clientX;
      startY = e.clientY;
      startTx = tx;
      startTy = ty;

      try {
        pill.setPointerCapture(e.pointerId);
      } catch {
        // Ignore pointer capture errors on synthetic events
      }
      e.preventDefault();
    });

    pill.addEventListener('pointermove', (e: PointerEvent) => {
      if (!dragging || e.pointerId !== activePointerId) return;
      tx = Math.min(maxTx, Math.max(minTx, startTx + (e.clientX - startX)));
      ty = Math.min(maxTy, Math.max(minTy, startTy + (e.clientY - startY)));
      pill.style.transform = `translate3d(${tx}px, ${ty}px, 0)`;
    });

    const endDrag = (e: PointerEvent): void => {
      if (!dragging || e.pointerId !== activePointerId) return;
      dragging = false;
      activePointerId = -1;
      try {
        if (pill.hasPointerCapture(e.pointerId)) {
          pill.releasePointerCapture(e.pointerId);
        }
      } catch {
        // Ignore release errors
      }
    };

    pill.addEventListener('pointerup', endDrag);
    pill.addEventListener('pointercancel', endDrag);
  }

  function paintHeroBackdrop(): void {
    if (!heroRoot || !heroCanvas) return;
    drawAuroraCanvas(heroCanvas, heroRoot.clientWidth, heroRoot.clientHeight, isDarkTheme(), 'hero', true);
  }

  function paintDownloadsBackdrop(): void {
    if (!dlRoot || !dlCanvas) return;
    downloadsDrawn = true;
    drawAuroraCanvas(dlCanvas, dlRoot.clientWidth, dlRoot.clientHeight, isDarkTheme(), 'downloads', true);
  }

  requestAnimationFrame(paintHeroBackdrop);
  initDraggableLens(heroRoot, heroLens);

  if (dlRoot) {
    if ('IntersectionObserver' in window) {
      const io = new IntersectionObserver(
        (entries) => {
          for (const entry of entries) {
            if (entry.isIntersecting) {
              io.disconnect();
              paintDownloadsBackdrop();
              break;
            }
          }
        },
        { rootMargin: '320px 0px' },
      );
      io.observe(dlRoot);
    } else {
      requestAnimationFrame(paintDownloadsBackdrop);
    }
  }

  window.addEventListener('glidedrop:ui-change', (ev: Event) => {
    const customEv = ev as CustomEvent<{ themeChanged?: boolean }>;
    if (!customEv.detail?.themeChanged) return;
    requestAnimationFrame(() => {
      paintHeroBackdrop();
      if (downloadsDrawn) {
        paintDownloadsBackdrop();
      }
    });
  });

  if ('ResizeObserver' in window) {
    let heroResizeTimer: ReturnType<typeof setTimeout> | undefined;
    let dlResizeTimer: ReturnType<typeof setTimeout> | undefined;

    if (heroRoot && heroCanvas) {
      const heroRo = new ResizeObserver((entries) => {
        const entry = entries[entries.length - 1];
        if (!entry) return;
        const { width, height } = entry.contentRect;
        clearTimeout(heroResizeTimer);
        heroResizeTimer = setTimeout(() => {
          drawAuroraCanvas(heroCanvas, width, height, isDarkTheme(), 'hero', false);
        }, 260);
      });
      heroRo.observe(heroRoot);
    }

    if (dlRoot && dlCanvas) {
      const dlRo = new ResizeObserver((entries) => {
        if (!downloadsDrawn) return;
        const entry = entries[entries.length - 1];
        if (!entry) return;
        const { width, height } = entry.contentRect;
        clearTimeout(dlResizeTimer);
        dlResizeTimer = setTimeout(() => {
          drawAuroraCanvas(dlCanvas, width, height, isDarkTheme(), 'downloads', false);
        }, 260);
      });
      dlRo.observe(dlRoot);
    }
  }
}
