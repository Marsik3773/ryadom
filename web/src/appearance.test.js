import test from 'node:test';
import assert from 'node:assert/strict';
import { readAndroidDesign } from '../android-design.mjs';
import { resolveAppearance } from './appearance.js';

const design = await readAndroidDesign();

test('uses the Android order, default and system colour scheme', () => {
  assert.deepEqual(design.order, [5, 1, 2, 3, 4, 6]);
  assert.equal(resolveAppearance(design, {}, true).colors[0], '000000');
  assert.equal(resolveAppearance(design, { mode: 1 }, true).colors[0], 'ffffff');
  assert.equal(resolveAppearance(design, { mode: 2 }, false).colors[0], '000000');
  assert.equal(resolveAppearance(design, { style: 99, mode: 99, accent: 99 }, false).style, 5);
});

test('matches each Android palette and only overrides the accent colours', () => {
  for (const style of design.order) {
    for (const dark of [false, true]) {
      const palette = dark ? 'dark' : 'light';
      const base = resolveAppearance(design, { style }, dark);
      const withAccent = resolveAppearance(design, { style, accent: 3 }, dark);
      assert.deepEqual(base.colors, design.styles[style][palette]);
      const expected = [...base.colors];
      if (style !== 5) expected.splice(5, 2, ...design.styles[2][palette].slice(5, 7));
      assert.deepEqual(withAccent.colors, expected);
    }
  }
});
