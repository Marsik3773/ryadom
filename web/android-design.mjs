import { readFile } from 'node:fs/promises';

const designPath = '../app/src/main/java/dev/ryadom/app/Design.java';
const activityPath = '../app/src/main/java/dev/ryadom/app/MainActivity.java';
const symbols = ['brand', 'today', 'alarm', 'notes', 'settings', 'add', 'archive', 'close', 'wake', 'folder'];

function declaration(java, name) {
  const result = java.match(new RegExp(String.raw`\b${name}\s*=\s*\{([\s\S]*?)\};`));
  if (!result) throw new Error(`Android design declaration missing: ${name}`);
  return result[1];
}
const words = source => Array.from(source.matchAll(/"([^"]*)"/g), match => match[1]);
const numbers = source => Array.from(source.matchAll(/\d+/g), match => Number(match[0]));
const palette = source => Array.from(source.matchAll(/\{([^{}]+)\}/g), match => words(match[1]));
const attributes = source => Object.fromEntries(
  Array.from(source.matchAll(/android:(\w+)="([^"]*)"/g), match => [match[1], match[2]])
);

export function parseDesign(java, activity) {
  const names = words(declaration(java, 'NAMES'));
  const order = numbers(declaration(activity, 'styles'));
  const light = palette(declaration(java, 'LIGHT'));
  const dark = palette(declaration(java, 'DARK'));
  const radii = numbers(declaration(java, 'corners'));
  const fonts = words(declaration(java, 'titles'));
  const weights = numbers(declaration(java, 'weights'));
  if (![light, dark, radii, fonts, weights].every(items => items.length === names.length)
      || ![...light, ...dark].every(colors => colors.length === 11 && colors.every(color => /^[a-f0-9]{6}$/i.test(color)))
      || !order.length || order.some(index => !names[index])) {
    throw new Error('Android styles and palettes do not match.');
  }
  return {
    order,
    modes: words(declaration(java, 'MODES')),
    accents: words(declaration(java, 'ACCENTS')),
    styles: names.map((name, index) => ({
      name, light: light[index], dark: dark[index], radius: radii[index], font: fonts[index], weight: weights[index]
    }))
  };
}

export async function readAndroidDesign() {
  const [java, activity, icons] = await Promise.all([
    readFile(new URL(designPath, import.meta.url), 'utf8'),
    readFile(new URL(activityPath, import.meta.url), 'utf8'),
    Promise.all(symbols.map(async name => {
      const source = await readFile(new URL(`../app/src/main/res/drawable/ic_${name}.xml`, import.meta.url), 'utf8');
      const vector = attributes(source.match(/<vector\b[^>]*>/)?.[0] || '');
      const paths = Array.from(source.matchAll(/<path\b[^>]*\/>/g), match => attributes(match[0]));
      if (!vector.viewportWidth || !vector.viewportHeight || !paths.length) throw Error(`Invalid vector: ${name}`);
      return [name, { viewBox: `0 0 ${vector.viewportWidth} ${vector.viewportHeight}`, paths }];
    }))
  ]);
  return { ...parseDesign(java, activity), icons: Object.fromEntries(icons) };
}
