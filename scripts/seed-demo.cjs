// Fills a fresh server with demo snags + photos (used by the Android tests in CI).
// Usage: node scripts/seed-demo.cjs http://127.0.0.1:3000
const sharp = require('sharp');
const B = process.argv[2];
const j = (path, method, body) => fetch(B + path, { method, headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }).then(r => r.json());
const img = (hue, label) => sharp(Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="1600" height="1200">
  <defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="hsl(${hue},25%,78%)"/><stop offset="1" stop-color="hsl(${hue},20%,55%)"/></linearGradient></defs>
  <rect width="1600" height="1200" fill="url(#g)"/><rect x="0" y="880" width="1600" height="320" fill="hsl(${hue},15%,40%)"/>
  <ellipse cx="800" cy="600" rx="170" ry="120" fill="none" stroke="#e11d48" stroke-width="18"/>
  <text x="60" y="140" font-size="90" font-family="sans-serif" fill="rgba(0,0,0,.45)">${label}</text></svg>`)).jpeg().toBuffer();
(async () => {
  await j('/api/settings', 'PUT', { propertyName: 'Plot 14, Meadow View', address: '14 Meadow View, Ashford', builder: 'Northgate Homes', preparedBy: 'Alex' });
  const rooms = await (await fetch(B + '/api/rooms')).json();
  const id = n => rooms.find(r => r.name === n).id;
  const snags = [
    ['Kitchen', 'Chipped worktop near hob', 'Left of hob', 'kitchen', 'high', 'open', 30, 2],
    ['Kitchen', 'Cupboard door misaligned', 'Corner unit', 'kitchen', 'medium', 'reported', 200, 1],
    ['Kitchen', 'Sealant gap behind sink', '', 'sealant', 'low', 'fixed', 190, 1],
    ['Living Room', 'Paint drips on skirting', 'By bay window', 'paint', 'medium', 'reported', 40, 1],
    ['Living Room', 'Hairline crack above door', '', 'plaster', 'low', 'open', 20, 0],
    ['En-suite 1', 'Grout missing between tiles', 'Shower wall', 'tiling', 'high', 'open', 170, 1],
    ['Bedroom 2', 'Window won\'t lock', '', 'doors & windows', 'high', 'reported', 220, 0],
    ['Landing', 'Squeaky floorboard', 'Top of stairs', 'flooring', 'low', 'closed', 30, 0],
    ['Garage', 'Socket not working', 'Rear wall', 'electrical', 'medium', 'open', 0, 0],
  ];
  for (const [room, title, location, category, priority, status, hue, n] of snags) {
    const s = await j('/api/snags', 'POST', { room_id: id(room), title, location, category, priority, status,
      description: title.startsWith('Chipped') ? 'Small chip on the front edge of the quartz worktop, about 5mm across. Noticed at handover.' : '' });
    for (let i = 0; i < n; i++) {
      const fd = new FormData();
      fd.append('kind', i === 1 ? 'after' : 'before');
      fd.append('photos', new Blob([await img(hue + i * 40, title.split(' ')[0].toUpperCase())], { type: 'image/jpeg' }), 'p.jpg');
      await fetch(`${B}/api/snags/${s.id}/photos`, { method: 'POST', body: fd });
    }
  }
  console.log('seeded', snags.length);
})();
