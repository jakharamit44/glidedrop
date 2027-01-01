import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import test from 'node:test';

const stylesDir = new URL('../src/styles/', import.meta.url);
const styleFiles = readdirSync(stylesDir)
  .filter((f) => f.endsWith('.css'))
  .sort()
  .map((name) => [name, readFileSync(new URL(name, stylesDir), 'utf8')]);

const tokensCss = readFileSync(new URL('../src/styles/tokens.css', import.meta.url), 'utf8');
const baseCss = readFileSync(new URL('../src/styles/base.css', import.meta.url), 'utf8');
const heroCss = readFileSync(new URL('../src/styles/hero.css', import.meta.url), 'utf8');
const sectionsCss = readFileSync(new URL('../src/styles/sections.css', import.meta.url), 'utf8');
const receiveCss = readFileSync(new URL('../src/styles/receive.css', import.meta.url), 'utf8');
const responsiveCss = readFileSync(new URL('../src/styles/responsive.css', import.meta.url), 'utf8');
const heroAstro = readFileSync(new URL('../src/components/Hero.astro', import.meta.url), 'utf8');
const downloadsAstro = readFileSync(new URL('../src/components/Downloads.astro', import.meta.url), 'utf8');
const receiveAstro = readFileSync(new URL('../src/pages/receive.astro', import.meta.url), 'utf8');
const themeTs = readFileSync(new URL('../src/scripts/theme.ts', import.meta.url), 'utf8');
const heroStageTs = readFileSync(new URL('../src/scripts/hero-stage.ts', import.meta.url), 'utf8');
const receiveTs = readFileSync(new URL('../src/scripts/receive.ts', import.meta.url), 'utf8');

function extractBlock(css, headerRegex) {
  const match = headerRegex.exec(css);
  assert.ok(match, `missing block matching ${headerRegex}`);
  const start = css.indexOf('{', match.index);
  let depth = 0;
  for (let i = start; i < css.length; i++) {
    if (css[i] === '{') depth++;
    else if (css[i] === '}') {
      depth--;
      if (depth === 0) return css.slice(start + 1, i);
    }
  }
  throw new Error(`unclosed block for ${headerRegex}`);
}

function parseTokens(block) {
  const map = {};
  for (const [, name, value] of block.matchAll(/(--[a-z0-9-]+)\s*:\s*([^;]+);/gi)) {
    map[name] = value.trim();
  }
  return map;
}

function parseColor(value) {
  const hex = /^#([0-9a-f]{6})$/i.exec(value);
  if (hex) {
    const h = hex[1];
    return {
      r: parseInt(h.slice(0, 2), 16),
      g: parseInt(h.slice(2, 4), 16),
      b: parseInt(h.slice(4, 6), 16),
      a: 1,
    };
  }
  const rgba = /^rgba?\(\s*([0-9.]+)\s*,\s*([0-9.]+)\s*,\s*([0-9.]+)(?:\s*,\s*([0-9.]+))?\s*\)$/i.exec(value);
  if (rgba) {
    return {
      r: Number(rgba[1]),
      g: Number(rgba[2]),
      b: Number(rgba[3]),
      a: rgba[4] === undefined ? 1 : Number(rgba[4]),
    };
  }
  const grad = /rgba?\([^)]+\)/i.exec(value);
  if (grad) return parseColor(grad[0]);
  throw new Error(`unsupported color format: ${value}`);
}

function composite(fg, bg) {
  return {
    r: fg.r * fg.a + bg.r * (1 - fg.a),
    g: fg.g * fg.a + bg.g * (1 - fg.a),
    b: fg.b * fg.a + bg.b * (1 - fg.a),
    a: 1,
  };
}

function luminance({ r, g, b }) {
  const ch = [r, g, b].map((v) => {
    const s = v / 255;
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  });
  return 0.2126 * ch[0] + 0.7152 * ch[1] + 0.0722 * ch[2];
}

function contrastRatio(c1, c2) {
  const l1 = luminance(c1);
  const l2 = luminance(c2);
  return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
}

test('no stylesheet uses transition: all', () => {
  for (const [name, css] of styleFiles) {
    assert.doesNotMatch(css, /transition\s*:\s*all\b/i, `${name} must not use transition: all`);
  }
});

test('non-compositor box-shadow transitions are removed from .glass-slider-thumb and .btn-primary', () => {
  const thumbBlock = extractBlock(heroCss, /\.glass-slider-thumb\s*\{/);
  const btnBlock = extractBlock(baseCss, /\.btn-primary\s*\{/);
  const thumbTrans = /transition\s*:([^;]+);/.exec(thumbBlock)?.[1] ?? '';
  const btnTrans = /transition\s*:([^;]+);/.exec(btnBlock)?.[1] ?? '';
  assert.ok(thumbTrans.length > 0, '.glass-slider-thumb should keep compositor transition');
  assert.ok(btnTrans.length > 0, '.btn-primary should keep compositor transition');
  assert.doesNotMatch(thumbTrans, /box-shadow/);
  assert.doesNotMatch(btnTrans, /box-shadow/);
});

test('-webkit-backdrop-filter precedes backdrop-filter in all stylesheets', () => {
  for (const [name, css] of styleFiles) {
    const lines = css.split(/\r?\n/);
    lines.forEach((line, idx) => {
      if (/^\s*backdrop-filter:/.test(line)) {
        assert.match(lines[idx - 1] ?? '', /^\s*-webkit-backdrop-filter:/, `${name}:${idx + 1}`);
      }
      if (/^\s*-webkit-backdrop-filter:/.test(line)) {
        assert.match(lines[idx + 1] ?? '', /^\s*backdrop-filter:/, `${name}:${idx + 1}`);
      }
    });
  }
});

test('mobile navigation drawer sets footer.inert alongside main.inert', () => {
  assert.match(themeTs, /const footer = document\.querySelector\('footer'\);/);
  assert.match(themeTs, /main\.inert = open;[\s\S]*?footer\.inert = open;/);
});

test('receive controls expose accessible names, titles, focus management, and recovery copy', () => {
  assert.match(receiveTs, /btn\.setAttribute\('aria-label', `Save \$\{cleanName\}`\)/);
  assert.match(receiveTs, /title\.title = cleanName;/);
  assert.match(receiveTs, /progressLabel\.title = label;/);
  assert.match(receiveTs, /Browser could not compute E2EE handshake proof\. Try a modern browser or reload\./);
  assert.match(receiveTs, /Could not verify encrypted manifest — invalid QR link\. Ask the sender for a fresh link\./);
  assert.match(receiveAstro, /id="relay-confirm-box"[^>]*role="region"[^>]*aria-label="Custom relay confirmation"/);
  assert.match(receiveTs, /relayConfirmBtn\.focus\(\);/);
  assert.match(receiveTs, /ev\.key === 'Escape'/);
  assert.match(receiveTs, /cancelDownloadBtn\.focus\(\);/);
  assert.match(receiveTs, /restoreTriggerFocus\(\)/);
  assert.match(receiveAstro, /class="trust-strip" role="group" aria-label="Security properties"/);
  for (const match of heroAstro.matchAll(/<span class="transfer-name"[^>]*>/g)) {
    assert.match(match[0], /title=/, `missing title on ${match[0]}`);
  }
});

test('forced-colors, prefers-contrast, motion, and responsive safeguards are present', () => {
  assert.match(receiveCss, /@media \(forced-colors: active\)[\s\S]*?#download-progress[\s\S]*?CanvasText/);
  assert.match(receiveCss, /@media \(forced-colors: active\)[\s\S]*?#download-progress \.bar[\s\S]*?Highlight/);
  assert.match(receiveCss, /@media \(prefers-contrast: more\)/);
  const contrastMoreBlock = extractBlock(tokensCss, /@media \(prefers-contrast: more\)/);
  assert.match(contrastMoreBlock, /--glass-track:/);
  assert.match(contrastMoreBlock, /--glass-lens:/);
  assert.match(contrastMoreBlock, /--glass-row:/);

  const stagePanel = extractBlock(heroCss, /\.stage-panel\s*\{/);
  assert.match(stagePanel, /transition:[\s\S]*visibility/);

  const radarBlock = extractBlock(heroCss, /\.radar-pulse\s*\{/);
  const animMatch = /radarRipple\s+([0-9.]+)s\s+[^;]+\s+(\d+)\s*;/.exec(radarBlock);
  assert.ok(animMatch, 'radar-pulse must declare finite radarRipple animation');
  const delayMatch = /animation-delay:\s*([0-9.]+)s/.exec(extractBlock(heroCss, /\.radar-pulse-delay\s*\{/));
  const totalSec = Number(animMatch[1]) * Number(animMatch[2]) + Number(delayMatch?.[1] ?? 0);
  assert.ok(totalSec <= 5, `radar-pulse total duration ${totalSec}s exceeds 5s`);
  assert.match(heroStageTs, /IntersectionObserver/);
  assert.match(heroStageTs, /visibilitychange/);

  assert.match(extractBlock(heroCss, /\.glass-slider-controls\s*\{/), /flex-wrap:\s*wrap;/);
  assert.doesNotMatch(extractBlock(heroCss, /\.seg-btn\s*\{/), /white-space:\s*nowrap;/);
  assert.match(extractBlock(heroCss, /\.glass-slider-wrap:has\(\.glass-slider-input:not\(:disabled\):active\)/), /scale\(1\.06\)/);
  assert.match(heroCss, /@supports not selector\(:has\(\*\)\)[\s\S]*?\.glass-slider-input:focus-visible/);
  assert.match(extractBlock(baseCss, /h1\s*\{/), /line-height:\s*1\.1;/);
  assert.match(responsiveCss, /\.glass-readout-pill\s*\{\s*min-width:\s*0;/);
});

test('WCAG 1.4.3 and 1.4.11 contrast checks pass across Light/Dark x Frosted/Crystal', () => {
  const light = parseTokens(extractBlock(tokensCss, /html\[data-theme="light"\]\s*\{/));
  const dark = parseTokens(extractBlock(tokensCss, /html\[data-theme="dark"\]\s*\{/));
  const lightCrystal = {
    ...light,
    ...parseTokens(extractBlock(tokensCss, /html\[data-theme="light"\]\[data-glass-style="crystal"\]\s*\{/)),
  };
  const darkCrystal = {
    ...dark,
    ...parseTokens(extractBlock(tokensCss, /html\[data-theme="dark"\]\[data-glass-style="crystal"\]\s*\{/)),
  };

  // Hover color contract on /receive
  const hoverRule = extractBlock(receiveCss, /\.row-btn:not\(:disabled\):hover,\s*\.receive-upsell-cta:hover,\s*\.toggle-btn:not\(:disabled\):hover\s*\{/);
  assert.match(hoverRule, /color:\s*var\(--text-primary\);/);

  // Neutral vs ok lock dot contract
  assert.match(extractBlock(receiveCss, /\.receive-lock-dot\s*\{/), /background:\s*var\(--text-muted\);/);
  assert.match(extractBlock(receiveCss, /\.receive-lock-dot\[data-tone="ok"\]\s*\{/), /background:\s*var\(--success-text\);/);

  // Interactive control border tokens
  assert.match(extractBlock(heroCss, /\.glass-slider-track\s*\{/), /border:\s*1px solid var\(--control-border\);/);
  assert.match(extractBlock(heroCss, /\.glass-slider-thumb\s*\{/), /border:\s*1px solid var\(--control-border\);/);
  assert.match(extractBlock(heroCss, /\.filter-pill\s*\{/), /border:\s*1px solid var\(--control-border\);/);
  assert.match(extractBlock(heroCss, /\.cat-tile\s*\{/), /border:\s*1px solid var\(--control-border\);/);
  assert.match(extractBlock(sectionsCss, /\.copy-btn\s*\{/), /border:\s*1px solid var\(--control-border\);/);

  const darkThumbBorderMatch = extractBlock(heroCss, /html\[data-theme="dark"\] \.glass-slider-thumb\s*\{/).match(/border-color:\s*([^;]+);/);
  assert.ok(darkThumbBorderMatch, 'dark slider thumb must declare high-contrast border-color');

  const variants = [
    ['light-frosted', light, light['--control-border']],
    ['light-crystal', lightCrystal, lightCrystal['--control-border']],
    ['dark-frosted', dark, darkThumbBorderMatch[1].trim()],
    ['dark-crystal', darkCrystal, darkThumbBorderMatch[1].trim()],
  ];

  for (const [label, t, thumbBorder] of variants) {
    const bg = parseColor(t['--bg-base']);
    const card = composite(parseColor(t['--glass-card']), bg);
    const row = composite(parseColor(t['--glass-row']), card);
    const track = composite(parseColor(t['--glass-track']), card);
    const hoverSurface = composite(parseColor(t['--glass-lens']), row);
    const textPrimary = parseColor(t['--text-primary']);
    const controlBorderVsCard = composite(parseColor(t['--control-border']), card);
    const controlBorderVsTrack = composite(parseColor(t['--control-border']), track);
    const accent = parseColor(t['--accent']);
    const thumbEdgeVsAccent = composite(parseColor(thumbBorder), accent);
    const thumbEdgeVsCard = composite(parseColor(thumbBorder), card);
    const dotNeutral = parseColor(t['--text-muted']);
    const dotOk = parseColor(t['--success-text']);

    assert.ok(contrastRatio(textPrimary, hoverSurface) >= 4.5, `${label} .row-btn:hover text contrast < 4.5`);
    assert.ok(contrastRatio(controlBorderVsCard, card) >= 3.0, `${label} control border vs card < 3.0`);
    assert.ok(contrastRatio(controlBorderVsTrack, track) >= 3.0, `${label} control border vs track < 3.0`);
    assert.ok(contrastRatio(thumbEdgeVsCard, card) >= 3.0, `${label} thumb border vs card < 3.0`);
    if (label.startsWith('dark-')) {
      assert.ok(contrastRatio(thumbEdgeVsAccent, accent) >= 3.0, `${label} thumb border vs accent < 3.0`);
    }
    assert.ok(contrastRatio(dotNeutral, card) >= 3.0, `${label} neutral lock dot vs card < 3.0`);
    assert.ok(contrastRatio(dotOk, card) >= 3.0, `${label} ok lock dot vs card < 3.0`);
  }
});

test('mode pickers use radiogroup, panel controls keep tablist', () => {
  for (const id of ['approval-seg', 'settings-theme-seg', 'settings-glass-seg']) {
    const block = heroAstro.match(new RegExp(`id="${id}"[\\s\\S]*?</div>`))[0];
    assert.match(block, /role="radiogroup"/);
    assert.match(block, /role="radio"[^>]*aria-checked="true"/);
    assert.match(block, /role="radio"[^>]*aria-checked="false"/);
    assert.doesNotMatch(block, /role="tab"|aria-selected/);
  }
  for (const [id, src] of [['stage-dock', heroAstro], ['os-seg', downloadsAstro]]) {
    const block = src.match(new RegExp(`id="${id}"[\\s\\S]*?</div>`))[0];
    assert.match(block, /role="tablist"/);
    assert.match(block, /role="tab"[^>]*aria-selected=/);
  }
  const stateTs = readFileSync(new URL('../src/scripts/state.ts', import.meta.url), 'utf8');
  assert.match(stateTs, /radiogroup/);
  assert.match(stateTs, /ArrowDown/);
  assert.match(stateTs, /ArrowUp/);
});
