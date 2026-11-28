const appearanceKey = 'ryadom-appearance';
const colorNames = ['base', 'surface', 'ink', 'muted', 'line', 'accent', 'accent-soft', 'hero', 'hero-text', 'ok-bg', 'ok'];

export function resolveAppearance(design, preference, systemDark) {
  const style = design.order.includes(preference.style) ? preference.style : design.order[0];
  const mode = design.modes[preference.mode] && Number.isInteger(preference.mode) ? preference.mode : 0;
  const accent = design.accents[preference.accent] && Number.isInteger(preference.accent) ? preference.accent : 0;
  const dark = mode === 2 || mode === 0 && systemDark;
  const selected = design.styles[style];
  const colors = [...selected[dark ? 'dark' : 'light']];
  if (accent > 0 && style !== 5) {
    const highlights = design.styles[accent - 1][dark ? 'dark' : 'light'];
    colors[5] = highlights[5];
    colors[6] = highlights[6];
  }
  return { style, mode, accent, dark, colors, selected };
}

export function createAppearance(design) {
  const media = matchMedia('(prefers-color-scheme: dark)');
  let preference = {};
  try { preference = JSON.parse(localStorage.getItem(appearanceKey) || '{}') || {}; }
  catch { /* Use the Android defaults when storage is unavailable. */ }

  function apply() {
    const { style, dark, colors, selected } = resolveAppearance(design, preference, media.matches);
    const root = document.documentElement;
    root.dataset.style = String(style);
    root.dataset.theme = dark ? 'dark' : 'light';
    root.style.colorScheme = dark ? 'dark' : 'light';
    colors.forEach((color, index) => root.style.setProperty('--' + colorNames[index], '#' + color));
    root.style.setProperty('--radius', selected.radius + 'px');
    root.style.setProperty('--title-font', selected.font);
    root.style.setProperty('--clock-font', style === 2 ? 'plex' : selected.font);
    root.style.setProperty('--title-weight', String(selected.weight));
    root.style.setProperty('--clock-weight', String(style === 2 ? 500 : selected.weight));
    root.style.setProperty('--bold', style === 5 ? '580' : '700');
    document.querySelector('meta[name=theme-color]').content = '#' + colors[0];
  }

  apply();
  media.addEventListener('change', apply);
  window.addEventListener('storage', event => {
    if (event.key !== appearanceKey) return;
    try { preference = JSON.parse(event.newValue || '{}') || {}; }
    catch { preference = {}; }
    apply();
    window.dispatchEvent(new Event('ryadom-appearance-change'));
  });

  return {
    get current() { return resolveAppearance(design, preference, media.matches); },
    set(field, value) {
      preference = { ...preference, [field]: value };
      try { localStorage.setItem(appearanceKey, JSON.stringify(preference)); }
      catch { /* The current tab can still change its appearance. */ }
      apply();
    }
  };
}
