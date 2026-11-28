const formats = new Map();
export const weekdays = ['Пн', 'Вт', 'Ср', 'Чт', 'Пт', 'Сб', 'Вс'];
export const deviceZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone;

function parts(time, zone) {
  if (!formats.has(zone)) {
    formats.set(zone, new Intl.DateTimeFormat('en-CA', {
      timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23'
    }));
  }
  return Object.fromEntries(formats.get(zone).formatToParts(time)
    .filter(part => part.type !== 'literal').map(part => [part.type, Number(part.value)]));
}

const asUtc = p => Date.UTC(p.year, p.month - 1, p.day, p.hour ?? 0, p.minute ?? 0, p.second ?? 0);
const pad = n => String(n).padStart(2, '0');

export function zoneOf(alarm) {
  try { parts(0, alarm.zone); return alarm.zone || deviceZone(); }
  catch { return deviceZone(); }
}

export function localDateTime(time, zone = deviceZone()) {
  const p = parts(time, zone);
  return `${p.year}-${pad(p.month)}-${pad(p.day)}T${pad(p.hour)}:${pad(p.minute)}`;
}

export function wallTime(value, zone = deviceZone()) {
  const [year, month, day, hour, minute] = value.split(/[-T:]/).map(Number);
  if (!year || !month || !day || !Number.isInteger(hour) || !Number.isInteger(minute)) return 0;
  const target = Date.UTC(year, month - 1, day, hour, minute);
  const probes = [target - 86400000, target, target + 86400000];
  const candidates = [...new Set(probes.map(probe => target - (asUtc(parts(probe, zone)) - probe)))];
  const exact = candidates.filter(candidate => asUtc(parts(candidate, zone)) === target);
  if (exact.length) return Math.min(...exact);
  return candidates.map(time => [time, asUtc(parts(time, zone)) - target])
    .filter(([, diff]) => diff > 0).sort((a, b) => a[1] - b[1])[0]?.[0] ?? 0;
}

export function nextAlarm(alarm, after = Date.now()) {
  if (!alarm.enabled || !(alarm.at > 0)) return 0;
  if (!alarm.days) return alarm.at > after && alarm.at !== alarm.skip ? alarm.at : 0;
  const zone = zoneOf(alarm);
  const start = localDateTime(alarm.at, zone).slice(11);
  const date = new Date(asUtc({ ...parts(Math.max(after, alarm.at), zone), hour: 0, minute: 0, second: 0 }));
  for (let offset = 0; offset < 15; offset++, date.setUTCDate(date.getUTCDate() + 1)) {
    if (!(alarm.days & (1 << ((date.getUTCDay() + 6) % 7)))) continue;
    const at = wallTime(date.toISOString().slice(0, 10) + 'T' + start, zone);
    if (at >= alarm.at && at > after && at !== alarm.skip) return at;
  }
  return 0;
}

export function nextUsingSameTime(at, zone, now = Date.now()) {
  const today = localDateTime(now, zone).slice(0, 10);
  const time = localDateTime(at, zone).slice(11);
  const candidate = wallTime(today + 'T' + time, zone);
  if (candidate > now) return candidate;
  const tomorrow = new Date(today + 'T00:00:00Z');
  tomorrow.setUTCDate(tomorrow.getUTCDate() + 1);
  return wallTime(tomorrow.toISOString().slice(0, 10) + 'T' + time, zone);
}

export function recipient(alarm, members) {
  return alarm.target === 'other' ? members.find(id => id !== alarm.author) : (alarm.target || 'both');
}

export function offsetLabel(at, zone) {
  if (!zone) return '—';
  try {
    const minutes = (asUtc(parts(at, zone)) - Math.floor(at / 1000) * 1000) / 60000;
    const absolute = Math.abs(Math.round(minutes));
    return `UTC${minutes < 0 ? '−' : '+'}${Math.floor(absolute / 60)}${absolute % 60 ? ':' + pad(absolute % 60) : ''}`;
  } catch { return '—'; }
}
