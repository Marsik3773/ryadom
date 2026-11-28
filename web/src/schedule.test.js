import test from 'node:test';
import assert from 'node:assert/strict';
import { nextAlarm, nextUsingSameTime, offsetLabel, recipient, wallTime } from './schedule.js';

test('reads Android weekly masks and preserves wall time across DST', () => {
  const zone = 'Europe/Berlin';
  const at = wallTime('2026-03-28T07:30', zone);
  const next = wallTime('2026-03-29T07:30', zone);
  assert.equal(nextAlarm({ zone, at, days: 127, enabled: true }, at), next);
  assert.equal(next - at, 23 * 3600000);
});
test('matches Android gap and overlap resolution', () => {
  const zone = 'Europe/Berlin';
  assert.equal(wallTime('2026-03-29T02:30', zone), Date.parse('2026-03-29T01:30Z'));
  assert.equal(wallTime('2026-10-25T02:30', zone), Date.parse('2026-10-25T00:30Z'));
});
test('skips Android revisions and resolves personal alarms', () => {
  const at = Date.parse('2026-11-28T09:00Z');
  assert.equal(nextAlarm({ at, enabled: true, skip: at }, at - 1), 0);
  assert.equal(nextAlarm({ at, enabled: false }, at - 1), 0);
  assert.equal(recipient({ target: 'other', author: 'B' }, ['A', 'B', 'C']), 'A');
  assert.equal(nextUsingSameTime(at, 'UTC', at), at + 86400000);
  assert.equal(offsetLabel(at, 'Asia/Kathmandu'), 'UTC+5:45');
});
