import { channel, Lead, localDate } from '../leads/lead.models';

const day = 86_400_000;
const colors = ['#1677ff', '#13b5a4', '#faad14', '#8865df', '#fa6e7b'];
const dayLabel = new Intl.DateTimeFormat(undefined, {day: 'numeric', month: 'short', timeZone: 'UTC'});
const yearLabel = new Intl.DateTimeFormat(undefined, {month: 'short', year: 'numeric', timeZone: 'UTC'});

export function dateRange(period: string, today: Date) {
  const start = new Date(today);
  if (period === 'month') start.setDate(1);
  else start.setDate(start.getDate() - Number(period) + 1);
  return {start: localDate(start), end: localDate(today)};
}

// Use the local calendar day of each event. Calculate bucket widths in UTC to avoid DST drift.
export function acquisition(leads: Lead[], start: string, end: string, timeZone?:string) {
  const from = Date.parse(start);
  const until = Date.parse(end);
  if (!Number.isFinite(from) || !Number.isFinite(until) || from > until) return null;
  const days = (until - from) / day + 1;
  const interval = Math.ceil(days / 31);
  const format = days > 365 ? yearLabel : dayLabel;
  const buckets = Array.from({length: Math.ceil(days / interval)}, (_, index) => {
    const first = from + index * interval * day;
    const last = Math.min(first + (interval - 1) * day, until);
    const firstLabel = format.format(first);
    const lastLabel = format.format(last);
    return {
      start: new Date(first).toISOString().slice(0, 10),
      end: new Date(last).toISOString().slice(0, 10),
      label: firstLabel === lastLabel ? firstLabel : firstLabel + ' – ' + lastLabel,
      tick: firstLabel,
      count: 0
    };
  });
  const totals = new Map<string, number>();
  let count = 0;
  for (const lead of leads) {
    const created = Date.parse(localDate(new Date(lead.createdAt),timeZone));
    if (!(created >= from && created <= until)) continue;
    buckets[Math.floor((created-from) / (day * interval))].count++;
    const source = channel(lead).name;
    totals.set(source, (totals.get(source) ?? 0) + 1);
    count++;
  }
  let offset = 0;
  const sources = [...totals].sort((a, b) => b[1]-a[1]).map(([name, value], index) => {
    const percent = value / count * 100;
    const color = colors[index % colors.length];
    const stop = color + ' ' + offset + '% ' + (offset + percent) + '%';
    offset += percent;
    return {name, value, percent, color, stop};
  });
  const limit = Math.ceil(Math.max(1, ...buckets.map(bucket => bucket.count)) / 4) * 4;
  const points = buckets.map((bucket, index) => ({
    ...bucket, x: (index + 0.5) / buckets.length * 100, y: 100 - bucket.count * 100 / limit
  }));
  const path = points.map(point => point.x + ',' + point.y).join(' ');
  return {
    count, sources, interval, points,
    stops: 'conic-gradient(' + sources.map(s => s.stop).join(',') + ')',
    line: '0,' + points[0].y + ' ' + path + ' 100,' + points[points.length-1].y,
    ticks: [limit, limit*.75, limit*.5, limit*.25, 0],
    labels: points.length < 3 ? points : [points[0], points[Math.floor(points.length/2)], points[points.length-1]]
  };
}

export function ownerTotals(leads: Lead[]) {
  const owners = new Map<string, {name: string; open: number; won: number; lost: number}>();
  for (const lead of leads) {
    const owner = lead.primaryOwner;
    if (!owner) continue;
    const entry = owners.get(owner.membershipId) ?? {name: owner.displayName, open: 0, won: 0, lost: 0};
    if (lead.status === 'WON') entry.won++;
    else if (lead.status === 'LOST') entry.lost++;
    else entry.open++;
    owners.set(owner.membershipId, entry);
  }
  return [...owners.values()].sort((a, b) => b.open-a.open || b.won-a.won);
}
