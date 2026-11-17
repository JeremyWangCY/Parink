export type ThemeMode = 'dark' | 'light' | 'system';

function resolved(mode: ThemeMode): 'dark' | 'light' {
  if (mode !== 'system') return mode;
  return window.matchMedia?.('(prefers-color-scheme: light)').matches ? 'light' : 'dark';
}

export function applyTheme(mode: ThemeMode) {
  document.documentElement.dataset.theme = resolved(mode);
}

/** Wire the same setting as Android: dark, light or follow the OS. */
export function watchTheme(mode: ThemeMode) {
  applyTheme(mode);
  if (mode !== 'system' || !window.matchMedia) return () => undefined;
  const media = window.matchMedia('(prefers-color-scheme: light)');
  const listener = () => applyTheme('system');
  media.addEventListener('change', listener);
  return () => media.removeEventListener('change', listener);
}
