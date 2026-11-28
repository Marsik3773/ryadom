import { build } from 'esbuild';
import { cp, rm } from 'node:fs/promises';
import { readAndroidDesign } from './android-design.mjs';

await rm('dist', { recursive: true, force: true });
await cp('public', 'dist', { recursive: true });
await cp('../app/src/main/assets/fonts', 'dist/fonts', { recursive: true });
await build({
  entryPoints: ['src/app.js'],
  outfile: 'dist/app.js',
  bundle: true,
  format: 'esm',
  minify: true,
  target: ['safari16.4', 'chrome110', 'firefox115'],
  define: { __ANDROID_DESIGN__: JSON.stringify(await readAndroidDesign()) }
});
