// Generates Android launcher icons (legacy + adaptive foreground) from the app's house glyph.
import sharp from 'sharp';
import fs from 'node:fs';
const res = new URL('../android/app/src/main/res/', import.meta.url).pathname;
const glyph = (size, pad) => `
<svg xmlns="http://www.w3.org/2000/svg" viewBox="${-pad} ${-pad} ${512 + 2 * pad} ${512 + 2 * pad}" width="${size}" height="${size}">
  <path d="M256 112 104 232v168h304V232z" fill="none" stroke="#fff" stroke-width="28" stroke-linejoin="round"/>
  <circle cx="256" cy="300" r="58" fill="#fbbf24"/>
  <path d="M256 268v38" stroke="#1d4ed8" stroke-width="16" stroke-linecap="round"/>
  <circle cx="256" cy="330" r="9" fill="#1d4ed8"/>
</svg>`;
const legacySvg = fs.readFileSync(new URL('../public/icons/icon.svg', import.meta.url));
const densities = { mdpi: 1, hdpi: 1.5, xhdpi: 2, xxhdpi: 3, xxxhdpi: 4 };
for (const [d, k] of Object.entries(densities)) {
  const dir = `${res}mipmap-${d}`;
  fs.mkdirSync(dir, { recursive: true });
  // Legacy icon (pre-Android 8): 48dp, rounded square
  const s = Math.round(48 * k);
  const mask = Buffer.from(`<svg width="${s}" height="${s}"><rect width="${s}" height="${s}" rx="${s * 0.18}"/></svg>`);
  await sharp(legacySvg).resize(s, s).composite([{ input: mask, blend: 'dest-in' }]).png().toFile(`${dir}/ic_launcher.png`);
  // Adaptive foreground: 108dp canvas, glyph kept inside the 66dp safe zone
  const f = Math.round(108 * k);
  await sharp(Buffer.from(glyph(f, 512 * 0.3))).png().toFile(`${dir}/ic_launcher_foreground.png`);
}
console.log('android icons written');
