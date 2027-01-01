export type OsKey = 'macos' | 'android' | 'windows';

interface ReleaseState {
  activeOs: OsKey;
  winSetupName: string;
}

const winBtn = typeof document !== 'undefined'
  ? document.getElementById('dl-win-setup-btn')
  : null;

export const releaseState: ReleaseState = {
  activeOs: 'macos',
  winSetupName: winBtn?.getAttribute('data-win-setup') || winBtn?.textContent?.trim() || 'GlideDrop-Setup.exe',
};

export function updateVerifyCommand(): void {
  const cmdEl = document.getElementById('gatekeeper-cmd');
  if (!cmdEl) return;

  if (releaseState.activeOs === 'windows') {
    cmdEl.textContent = `Get-FileHash ${releaseState.winSetupName} -Algorithm SHA256`;
  } else if (releaseState.activeOs === 'android') {
    cmdEl.textContent = 'sha256sum -c SHA256SUMS.txt';
  } else {
    cmdEl.textContent = 'shasum -a 256 -c SHA256SUMS.txt';
  }
}

export function bindTablistKeyboard(container: HTMLElement | null, itemSelector: string): void {
  if (!container) return;

  container.addEventListener('keydown', (e: KeyboardEvent) => {
    const key = e.key;
    const radio = container.getAttribute('role') === 'radiogroup';
    const next = key === 'ArrowRight' || (radio && key === 'ArrowDown');
    const prev = key === 'ArrowLeft' || (radio && key === 'ArrowUp');
    if (!next && !prev && key !== 'Home' && key !== 'End') return;

    const items = Array.from(container.querySelectorAll<HTMLElement>(itemSelector));
    const currentIndex = document.activeElement instanceof HTMLElement
      ? items.indexOf(document.activeElement)
      : -1;
    if (currentIndex === -1 || items.length === 0) return;

    e.preventDefault();
    let nextIndex = currentIndex;
    if (next) nextIndex = (currentIndex + 1) % items.length;
    else if (prev) nextIndex = (currentIndex - 1 + items.length) % items.length;
    else if (key === 'Home') nextIndex = 0;
    else if (key === 'End') nextIndex = items.length - 1;

    items[nextIndex].focus();
    items[nextIndex].click();
  });
}
