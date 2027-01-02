import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const hero = readFileSync(new URL('../src/components/Hero.astro', import.meta.url), 'utf8');
const layout = readFileSync(new URL('../src/layouts/Layout.astro', import.meta.url), 'utf8');
const receivePage = readFileSync(new URL('../src/pages/receive.astro', import.meta.url), 'utf8');
const themeScript = readFileSync(new URL('../src/scripts/theme.ts', import.meta.url), 'utf8');
const mainScript = readFileSync(new URL('../src/scripts/main.ts', import.meta.url), 'utf8');
const receiveScript = readFileSync(new URL('../src/scripts/receive.ts', import.meta.url), 'utf8');
const tokensCss = readFileSync(new URL('../src/styles/tokens.css', import.meta.url), 'utf8');
const baseCss = readFileSync(new URL('../src/styles/base.css', import.meta.url), 'utf8');
const headerCss = readFileSync(new URL('../src/styles/header.css', import.meta.url), 'utf8');
const heroCss = readFileSync(new URL('../src/styles/hero.css', import.meta.url), 'utf8');

test('Settings panel exposes Frosted vs Crystal glass style tablist with ARIA roles', () => {
  assert.match(
    hero,
    /id="settings-glass-seg"[^>]*role="radiogroup"[^>]*aria-label="Glass style"/,
  );
  assert.match(
    hero,
    /role="radio"[^>]*aria-checked="true"[^>]*tabindex="0"[^>]*data-glassstyle="frosted"[^>]*>Frosted<\/button>/,
  );
  assert.match(
    hero,
    /role="radio"[^>]*aria-checked="false"[^>]*tabindex="-1"[^>]*data-glassstyle="crystal"[^>]*>Crystal<\/button>/,
  );
});

test('Liquid Glass preview slider exposes accessible range, label, valuetext, readout, and droplet thumb', () => {
  assert.match(hero, /id="glass-intensity-slider"/);
  assert.match(hero, /id="glass-intensity-slider"[\s\S]*?type="range"/);
  assert.match(hero, /id="glass-intensity-slider"[\s\S]*?min="0"/);
  assert.match(hero, /id="glass-intensity-slider"[\s\S]*?max="100"/);
  assert.match(hero, /id="glass-intensity-slider"[\s\S]*?aria-label="Liquid Glass intensity"/);
  assert.match(hero, /id="glass-intensity-slider"[\s\S]*?aria-valuetext="Balanced · 75%"/);
  assert.match(hero, /id="glass-intensity-readout"[^>]*aria-live="polite"[^>]*>Balanced · 75%<\/span>/);
  assert.match(hero, /class="glass-slider-thumb" aria-hidden="true"/);
});

test('Layout and receive pages default to frosted and restore glidedrop_glass_style before paint', () => {
  for (const [name, source] of [
    ['Layout.astro', layout],
    ['receive.astro', receivePage],
  ]) {
    assert.match(source, /<html lang="en" data-theme="light" data-glass-style="frosted">/, name);
    assert.match(
      source,
      /localStorage\.getItem\('glidedrop_glass_style'\)\s*===\s*'crystal'\s*\?\s*'crystal'\s*:\s*'frosted'/,
      name,
    );
    assert.match(source, /document\.documentElement\.dataset\.glassStyle\s*=\s*glassStyle/, name);
  }
});

test('main.ts and receive.ts wire initGlassStyle alongside initTheme', () => {
  assert.match(mainScript, /import \{[^}]*\binitGlassStyle\b[^}]*\} from '\.\/theme'/);
  assert.match(mainScript, /initTheme\(\);\s*initGlassStyle\(\);/);
  assert.match(receiveScript, /import \{[^}]*\binitGlassStyle\b[^}]*\} from '\.\/theme'/);
  assert.match(receiveScript, /initTheme\(\);\s*initGlassStyle\(\);/);
});

test('theme.ts persists glidedrop_glass_style, suppresses swap transitions, and binds keyboard nav', () => {
  assert.match(themeScript, /export function initGlassStyle\(\): void/);
  assert.match(themeScript, /localStorage\.setItem\('glidedrop_glass_style', next\)/);
  assert.match(themeScript, /suppressTransitionsDuringThemeSwap\(commit\)/);
  assert.match(themeScript, /bindTablistKeyboard\(glassSeg, '\[data-glassstyle\]'\)/);
  assert.match(themeScript, /next === 'crystal' && current <= 2 \? 75 : current/);
});

test('Crystal optics tokens and accessibility fallbacks cover Light and Dark themes', () => {
  assert.match(tokensCss, /html\[data-theme="light"\]\[data-glass-style="crystal"\]/);
  assert.match(tokensCss, /html\[data-theme="dark"\]\[data-glass-style="crystal"\]/);
  assert.match(tokensCss, /--glass-card:\s*rgba\(255,\s*255,\s*255,\s*0\.34\)/);
  assert.match(tokensCss, /--glass-card:\s*rgba\(14,\s*18,\s*30,\s*0\.40\)/);
  assert.match(tokensCss, /--crystal-planes:/);
  assert.match(tokensCss, /--crystal-horizons:/);
  assert.match(tokensCss, /--crystal-card-sheen:/);
  assert.match(tokensCss, /--crystal-chrome-sheen:/);
  assert.match(tokensCss, /--crystal-lens-sheen:/);
  assert.match(tokensCss, /--glass-prism-sapphire:/);
  assert.match(tokensCss, /--glass-blur:\s*6px;/);
  assert.match(tokensCss, /--glass-saturate:\s*210%;/);
  assert.match(tokensCss, /--glass-contrast:\s*1\.06;/);
  assert.match(tokensCss, /@media \(prefers-reduced-transparency: reduce\)/);
  assert.match(tokensCss, /@media \(prefers-contrast: more\)/);
  assert.match(baseCss, /html\[data-glass-style="crystal"\] \.aurora-wallpaper::after/);
  assert.match(baseCss, /@media \(prefers-reduced-transparency: reduce\)[\s\S]*?\.aurora-wallpaper::after\s*\{\s*display:\s*none;/);
  assert.match(baseCss, /@media \(forced-colors: active\)[\s\S]*?\.aurora-wallpaper::before,\s*\.aurora-wallpaper::after\s*\{\s*display:\s*none;/);
  assert.match(baseCss, /@media \(forced-colors: active\)/);
  assert.match(baseCss, /html\[data-glass-style="crystal"\] \.glass-card/);
  assert.match(baseCss, /background:\s*var\(--crystal-card-sheen\),\s*var\(--glass-card\);/);
  assert.match(baseCss, /var\(--glass-blur,\s*22px\)/);
  assert.match(baseCss, /var\(--glass-saturate,\s*180%\)/);
  assert.match(baseCss, /var\(--glass-contrast,\s*1\)/);
  assert.match(heroCss, /html\[data-glass-style="crystal"\] \.glass-slider-thumb/);
  assert.match(heroCss, /@media \(prefers-reduced-transparency: reduce\)/);
  assert.match(heroCss, /@media \(forced-colors: active\)/);
});

test('vendor-prefixed -webkit-backdrop-filter precedes unprefixed backdrop-filter for CSS minifiers', () => {
  for (const [name, source] of [
    ['base.css', baseCss],
    ['header.css', headerCss],
    ['hero.css', heroCss],
  ]) {
    const lines = source.split(/\r?\n/);
    lines.forEach((line, idx) => {
      if (/^\s*backdrop-filter:/.test(line)) {
        const prev = lines[idx - 1] ?? '';
        assert.match(prev, /^\s*-webkit-backdrop-filter:/, `${name}:${idx + 1} missing preceding -webkit-backdrop-filter`);
      }
      if (/^\s*-webkit-backdrop-filter:/.test(line)) {
        const next = lines[idx + 1] ?? '';
        assert.match(next, /^\s*backdrop-filter:/, `${name}:${idx + 1} missing trailing unprefixed backdrop-filter`);
      }
    });
  }
});
