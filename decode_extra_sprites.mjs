import fs from 'fs';
import path from 'path';
import zlib from 'zlib';

const BASE = 'https://raw.githubusercontent.com/DDDuoDuo/EndfieldHUD/main/Resources/WatchSource/';
const OUT_DIR = 'C:\\Users\\暮霞凌空\\.gemini\\antigravity\\scratch\\y700-hud-lockscreen-poc\\app\\src\\main\\assets\\watch_game';

const crcTable = new Uint32Array(256);
for (let n = 0; n < 256; n++) {
  let c = n;
  for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
  crcTable[n] = c >>> 0;
}
function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = crcTable[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length, 0);
  const t = Buffer.from(type, 'ascii');
  const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(Buffer.concat([t, data])), 0);
  return Buffer.concat([len, t, data, crc]);
}
function encodePng(w, h, rgba) {
  const stride = w * 4;
  const raw = Buffer.alloc((stride + 1) * h);
  for (let y = 0; y < h; y++) {
    raw[y * (stride + 1)] = 0;
    rgba.copy(raw, y * (stride + 1) + 1, y * stride, (y + 1) * stride);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8; ihdr[9] = 6;
  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0))
  ]);
}

const manifest = await (await fetch(BASE + 'textures.json')).json();
const byName = new Map();
for (const t of manifest) {
  if (t.decoded_mips_file && !byName.has(t.name)) byName.set(t.name, t);
}

const EXTRA = [
  'aim_rightbutton_bg01',
  'aim_rightbutton_bg02',
  'aim_rightbutton_bg03',
  'aim_rightbutton_bg04',
  'aim_button_bg01',
  'deco_right_line',
  'deco_arrowline',
  'deco_btn01',
  'deco_btn02',
  'icon_explore',
  'deco_ring_01',
  'deco_ring_02'
];

await Promise.all(EXTRA.map(async (name) => {
  const entry = byName.get(name);
  if (!entry) { console.log('MISSING:', name); return; }
  const r = await fetch(BASE + entry.decoded_mips_file);
  if (!r.ok) { console.log('ERR:', name, r.status); return; }
  const buf = Buffer.from(await r.arrayBuffer());
  const w = entry.width, h = entry.height;
  const baseBytes = w * h * 4;
  if (buf.length < baseBytes) return;
  const rgba = Buffer.alloc(baseBytes);
  const stride = w * 4;
  for (let y = 0; y < h; y++) {
    const srcRow = (h - 1 - y) * stride;
    const dstRow = y * stride;
    for (let x = 0; x < stride; x += 4) {
      rgba[dstRow + x]     = buf[srcRow + x + 2];
      rgba[dstRow + x + 1] = buf[srcRow + x + 1];
      rgba[dstRow + x + 2] = buf[srcRow + x];
      rgba[dstRow + x + 3] = buf[srcRow + x + 3];
    }
  }
  const png = encodePng(w, h, rgba);
  fs.writeFileSync(path.join(OUT_DIR, name + '.png'), png);
  console.log(`OK ${name.padEnd(26)} ${w}x${h} png=${(png.length/1024).toFixed(1)}KB`);
}));
