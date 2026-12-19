// Regenerates PNG app icons from public/icons/icon.svg
import sharp from 'sharp';
const src = new URL('../public/icons/icon.svg', import.meta.url).pathname;
const out = (name) => new URL(`../public/icons/${name}`, import.meta.url).pathname;
await sharp(src).resize(192, 192).png().toFile(out('icon-192.png'));
await sharp(src).resize(512, 512).png().toFile(out('icon-512.png'));
await sharp(src).resize(180, 180).png().toFile(out('apple-touch-icon.png'));
console.log('icons written');
