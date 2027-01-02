import { bindTablistKeyboard, releaseState, updateVerifyCommand, type OsKey } from './state';
import { isTrustedReleaseUrl } from './receive-security';

interface GitHubAsset {
  name?: string;
  browser_download_url?: string;
}

interface GitHubReleaseResponse {
  tag_name?: string;
  published_at?: string;
  assets?: GitHubAsset[];
}

export function initDownloads(): void {
  const seg = document.getElementById('os-seg');
  if (seg) {
    const panes: Record<OsKey, HTMLElement | null> = {
      macos: document.getElementById('dl-pane-macos'),
      android: document.getElementById('dl-pane-android'),
      windows: document.getElementById('dl-pane-windows'),
    };
    const selectOs = (osKey: OsKey): void => {
      const btns = seg.querySelectorAll<HTMLElement>('[data-os]');
      btns.forEach((btn) => {
        const active = btn.getAttribute('data-os') === osKey;
        btn.setAttribute('aria-selected', active ? 'true' : 'false');
        btn.setAttribute('tabindex', active ? '0' : '-1');
        if (active) {
          seg.style.setProperty('--idx', btn.getAttribute('data-idx') || '0');
        }
      });

      (Object.keys(panes) as OsKey[]).forEach((k) => {
        const pane = panes[k];
        if (!pane) return;
        const active = k === osKey;
        if (active) {
          pane.hidden = false;
          pane.setAttribute('aria-hidden', 'false');
          pane.removeAttribute('inert');
          pane.classList.add('is-active');
        } else {
          pane.classList.remove('is-active');
          pane.hidden = true;
          pane.setAttribute('aria-hidden', 'true');
          pane.setAttribute('inert', '');
        }
      });

      releaseState.activeOs = osKey;
      updateVerifyCommand();
    };

    seg.querySelectorAll<HTMLElement>('[data-os]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const nextOs = btn.getAttribute('data-os') as OsKey | null;
        if (!nextOs || nextOs === releaseState.activeOs) return;
        selectOs(nextOs);
      });
    });
    bindTablistKeyboard(seg, '[data-os]');

    const ua = navigator.userAgent || '';
    let detected: OsKey = 'macos';
    if (/Android/i.test(ua)) detected = 'android';
    else if (/Windows/i.test(ua)) detected = 'windows';
    selectOs(detected);
  }

  // Copy verification command with race-safe timeout cleanup
  const btns = document.querySelectorAll<HTMLElement>('[data-copy-target]');
  const statusEl = document.getElementById('copy-status');
  let statusTimer: ReturnType<typeof setTimeout> | null = null;

  function showStatus(btn: HTMLElement, ok: boolean): void {
    if (statusTimer) clearTimeout(statusTimer);
    if (statusEl) {
      statusEl.textContent = ok ? 'Copied command.' : 'Selected command.';
    }
    btn.textContent = ok ? 'Copied' : 'Selected';
    statusTimer = setTimeout(() => {
      btn.textContent = 'Copy verification command';
      if (statusEl) statusEl.textContent = '';
    }, 1800);
  }

  function selectTarget(target: HTMLElement): void {
    try {
      const range = document.createRange();
      range.selectNodeContents(target);
      const sel = window.getSelection();
      if (sel) {
        sel.removeAllRanges();
        sel.addRange(range);
      }
    } catch {
      // Ignore selection error
    }
  }

  function fallbackCopy(btn: HTMLElement, target: HTMLElement, txt: string): void {
    const ta = document.createElement('textarea');
    ta.value = txt;
    ta.setAttribute('readonly', '');
    ta.style.position = 'fixed';
    ta.style.left = '-9999px';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    ta.setSelectionRange(0, txt.length);
    let ok = false;
    try {
      ok = document.execCommand('copy');
    } catch {
      ok = false;
    }
    document.body.removeChild(ta);
    if (!ok) selectTarget(target);
    showStatus(btn, ok);
  }

  btns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const targetId = btn.getAttribute('data-copy-target');
      const target = targetId ? document.getElementById(targetId) : null;
      if (!target) return;
      const txt = (target.textContent || '').trim();
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard
          .writeText(txt)
          .then(() => showStatus(btn, true))
          .catch(() => fallbackCopy(btn, target, txt));
      } else {
        fallbackCopy(btn, target, txt);
      }
    });
  });

  // GitHub latest release synchronization
  const REPO = 'jakharamit44/glidedrop';
  const API_URL = `https://api.github.com/repos/${REPO}/releases/latest`;
  const CACHE_KEY = 'glidedrop_latest_release_v2';
  const CACHE_TTL_MS = 5 * 60 * 1000;

  const RELEASE_TAG_RE = /^v?\d+\.\d+\.\d+$/;

  function isValidCachedRelease(value: unknown): value is { ts: number; data: GitHubReleaseResponse } {
    if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
    const obj = value as Record<string, unknown>;
    if (typeof obj.ts !== 'number' || !Number.isFinite(obj.ts)) return false;
    if (!obj.data || typeof obj.data !== 'object' || Array.isArray(obj.data)) return false;
    const data = obj.data as Record<string, unknown>;
    if (typeof data.tag_name !== 'string' || !RELEASE_TAG_RE.test(data.tag_name.trim())) return false;
    if (data.assets !== undefined && !Array.isArray(data.assets)) return false;
    return true;
  }

  function applyReleaseData(release: GitHubReleaseResponse | null): void {
    if (!release || typeof release.tag_name !== 'string') return;

    const rawTag = release.tag_name.trim();
    if (!RELEASE_TAG_RE.test(rawTag)) return;
    const versionTag = rawTag.charAt(0).toLowerCase() === 'v' ? rawTag : `v${rawTag}`;
    const cleanVersion = versionTag.replace(/^v/i, '');
    const baseDownload = `https://github.com/${REPO}/releases/download/${encodeURIComponent(rawTag)}`;
    const assets = Array.isArray(release.assets) ? release.assets : [];

    function findAsset(ext: string | null, exactName?: string): { name: string; url: string } | null {
      for (const asset of assets) {
        if (!asset || typeof asset.name !== 'string' || !isTrustedReleaseUrl(asset.browser_download_url, REPO)) continue;
        if (exactName && asset.name === exactName) {
          return { name: asset.name, url: asset.browser_download_url };
        }
        if (ext && asset.name.toLowerCase().endsWith(ext)) {
          return { name: asset.name, url: asset.browser_download_url };
        }
      }
      return null;
    }

    const apkAsset = findAsset('.apk') || {
      name: `GlideDrop-${versionTag}.apk`,
      url: `${baseDownload}/GlideDrop-${versionTag}.apk`,
    };
    const winSetupAsset = findAsset(null, `GlideDrop-Setup-${versionTag}.exe`) || {
      name: `GlideDrop-Setup-${versionTag}.exe`,
      url: `${baseDownload}/GlideDrop-Setup-${versionTag}.exe`,
    };
    const winPortAsset = findAsset(null, `GlideDrop-${versionTag}.exe`) || {
      name: `GlideDrop-${versionTag}.exe`,
      url: `${baseDownload}/GlideDrop-${versionTag}.exe`,
    };
    const pkgAsset = findAsset('.pkg') || {
      name: `GlideDrop-${versionTag}.pkg`,
      url: `${baseDownload}/GlideDrop-${versionTag}.pkg`,
    };
    const dmgAsset = findAsset('.dmg') || {
      name: `GlideDrop-${versionTag}.dmg`,
      url: `${baseDownload}/GlideDrop-${versionTag}.dmg`,
    };
    const shaAsset = findAsset(null, 'SHA256SUMS.txt') || {
      name: 'SHA256SUMS.txt',
      url: `${baseDownload}/SHA256SUMS.txt`,
    };

    releaseState.winSetupName = winSetupAsset.name;
    updateVerifyCommand();

    const downloadsHeading = document.getElementById('downloads-heading');
    if (downloadsHeading) downloadsHeading.textContent = `Download GlideDrop ${versionTag}`;

    const heroPrimaryBtn = document.getElementById('hero-primary-btn');
    if (heroPrimaryBtn) heroPrimaryBtn.textContent = `Download GlideDrop ${versionTag}`;

    const heroShaLink = document.getElementById('hero-sha-link') as HTMLAnchorElement | null;
    if (heroShaLink) {
      heroShaLink.href = shaAsset.url;
      heroShaLink.textContent = `${versionTag} checksums`;
    }

    const dlApkBtn = document.getElementById('dl-apk-btn') as HTMLAnchorElement | null;
    if (dlApkBtn) {
      dlApkBtn.href = apkAsset.url;
      dlApkBtn.textContent = apkAsset.name;
    }

    const dlWinSetupBtn = document.getElementById('dl-win-setup-btn') as HTMLAnchorElement | null;
    if (dlWinSetupBtn) {
      dlWinSetupBtn.href = winSetupAsset.url;
      dlWinSetupBtn.textContent = winSetupAsset.name;
    }

    const dlWinPortBtn = document.getElementById('dl-win-port-btn') as HTMLAnchorElement | null;
    if (dlWinPortBtn) {
      dlWinPortBtn.href = winPortAsset.url;
      dlWinPortBtn.textContent = `${winPortAsset.name} (Portable)`;
    }

    const dlPkgBtn = document.getElementById('dl-pkg-btn') as HTMLAnchorElement | null;
    if (dlPkgBtn) {
      dlPkgBtn.href = pkgAsset.url;
      dlPkgBtn.textContent = `${pkgAsset.name} (Recommended)`;
    }

    const dlDmgBtn = document.getElementById('dl-dmg-btn') as HTMLAnchorElement | null;
    if (dlDmgBtn) {
      dlDmgBtn.href = dmgAsset.url;
      dlDmgBtn.textContent = dmgAsset.name;
    }

    const noteShaLink = document.getElementById('note-sha-link') as HTMLAnchorElement | null;
    if (noteShaLink) noteShaLink.href = shaAsset.url;

    const faqPkgName = document.getElementById('faq-pkg-name');
    if (faqPkgName) faqPkgName.textContent = pkgAsset.name;

    const footerText = document.getElementById('footer-version-text');
    if (footerText) {
      footerText.textContent = `GlideDrop ${versionTag} \u00B7 Open-Core Dual License`;
    }

    const schemaEl = document.getElementById('ld-json-schema');
    if (schemaEl && schemaEl.textContent) {
      try {
        const schema = JSON.parse(schemaEl.textContent) as { '@graph'?: Array<Record<string, unknown>> };
        if (schema && Array.isArray(schema['@graph'])) {
          for (const node of schema['@graph']) {
            if (node['@type'] === 'SoftwareApplication') {
              node.softwareVersion = cleanVersion;
              if (release.published_at) {
                node.datePublished = release.published_at.split('T')[0];
              }
              node.downloadUrl = [apkAsset.url, winSetupAsset.url, winPortAsset.url, pkgAsset.url, dmgAsset.url];
            } else if (node['@type'] === 'FAQPage' && Array.isArray(node.mainEntity)) {
              for (const q of node.mainEntity as Array<{ acceptedAnswer?: { text?: string } }>) {
                if (q?.acceptedAnswer && typeof q.acceptedAnswer.text === 'string' && q.acceptedAnswer.text.includes('Gatekeeper')) {
                  q.acceptedAnswer.text = `Verify your downloaded ${pkgAsset.name} or ${dmgAsset.name} against SHA256SUMS.txt from the official GitHub Release first. Community macOS builds are ad-hoc (self-signed); open via System Settings -> Privacy & Security -> Open Anyway.`;
                }
              }
            }
          }
          schemaEl.textContent = JSON.stringify(schema);
        }
      } catch {
        // Ignore schema parse errors
      }
    }
  }

  try {
    const cachedRaw = sessionStorage.getItem(CACHE_KEY);
    if (cachedRaw) {
      const parsed: unknown = JSON.parse(cachedRaw);
      if (isValidCachedRelease(parsed) && Date.now() - parsed.ts < CACHE_TTL_MS) {
        applyReleaseData(parsed.data);
        return;
      }
    }
  } catch {
    // Ignore storage read failure
  }

  fetch(API_URL, {
    headers: { Accept: 'application/vnd.github+json' },
  })
    .then((res) => {
      if (!res.ok) throw new Error(`GitHub API status ${res.status}`);
      return res.json() as Promise<GitHubReleaseResponse>;
    })
    .then((data) => {
      applyReleaseData(data);
      try {
        sessionStorage.setItem(CACHE_KEY, JSON.stringify({ ts: Date.now(), data }));
      } catch {
        // Ignore storage quota failure
      }
    })
    .catch(() => {
      // Keep build-time release links on network error
    });
}
