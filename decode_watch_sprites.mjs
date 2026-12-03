import fs from 'fs';
import path from 'path';
import zlib from 'zlib';

const BASE = 'https://raw.githubusercontent.com/DDDuoDuo/EndfieldHUD/main/Resources/WatchSource/';
const OUT_DIR = 'C:\\Users\\暮霞凌空\\.gemini\\antigravity\\scratch\\y700-hud-lockscreen-poc\\app\\src\\main\\assets\\watch_game';
fs.mkdirSync(OUT_DIR, { recursive: true });

// Minimal pure-JS PNG encoder (RGBA8 -> lossless PNG with zlib)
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
    raw[y * (stride + 1)] = 0; // filter None
    rgba.copy(raw, y * (stride + 1) + 1, y * stride, (y + 1) * stride);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8; ihdr[9] = 6; // 8-bit RGBA
  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0))
  ]);
}

// Fetch textures.json
const resp = await fetch(BASE + 'textures.json');
const manifest = await resp.json();
const byName = new Map();
for (const t of manifest) {
  if (t.decoded_mips_file && !byName.has(t.name)) byName.set(t.name, t);
}

const WANTED = [
  'map_spaceship',
  'ui_out_ring',
  'ui_mid_ring',
  'ui_out1_ring',
  'deco_inring01_1',
  'deco_botton_ring',
  'ui_triangle_fx',
  'ui_plus_fx',
  'ui_main_menu_logo_icon',
  'ui_main_menu_logo_bloom',
  'rightbutton_bg01',
  'rightbutton_bg02',
  'rightbutton_bg03',
  'rightbutton_bg04',
  'watchfactory_bg',
  'watchfactory_r_bg',
  'button_bg01',
  'ui_main_menu_banner_bg_1',
  'ui_main_menu_news_bar',
  'business_card_topic_bp_1_3',
  'icon_chr_0004_pelica',
  'quit_icon_bg',
  'quit_icon',
  'close_btn_bg',
  'ui_main_menu_option_btn',
  'ui_main_menu_mail_btn',
  'ui_main_menu_notice_btn',
  'icon_sapceship_room_icon_control_console',
  'item_ap',
  'item_originium_recharge',
  'currency_icon02',
  'charinfo_icon',
  'checkin_icon',
  'gacha_icon',
  'purchase_icon',
  'btn_techtree',
  'btn_hubdata',
  'adventurebook_icon',
  'battle_pass_icon',
  'domain_icon',
  'ui_main_menu_friend_btn',
  'icon_equipmake',
  'charfomation_icon',
  'wiki_icon',
  'valuables_icon',
  'gem_enhance_icon',
  'storage_icon'
];

// Inspect first file byte length vs w*h*4 to confirm raw BGRA8 layout
let totalBytes = 0;
async function decodeOne(name) {
  const entry = byName.get(name);
  if (!entry) { console.log('MISSING:', name); return; }
  const r = await fetch(BASE + entry.decoded_mips_file);
  if (!r.ok) { console.log('HTTP_ERR:', name, r.status); return; }
  const buf = Buffer.from(await r.arrayBuffer());
  const w = entry.width, h = entry.height;
  const baseBytes = w * h * 4;
  // Note: bgra-mips.bin stores base mip first (possibly followed by smaller mips). Check offset!
  let offset = 0;
  if (buf.length < baseBytes) {
    console.log('TOO_SMALL:', name, buf.length, '<', baseBytes);
    return;
  }
  // Convert BGRA8 -> RGBA8 with Y-flip (Unity textures are bottom-up)
  const rgba = Buffer.alloc(baseBytes);
  const stride = w * 4;
  for (let y = 0; y < h; y++) {
    const srcRow = (h - 1 - y) * stride + offset;
    const dstRow = y * stride;
    for (let x = 0; x < stride; x += 4) {
      rgba[dstRow + x]     = buf[srcRow + x + 2]; // R
      rgba[dstRow + x + 1] = buf[srcRow + x + 1]; // G
      rgba[dstRow + x + 2] = buf[srcRow + x];     // B
      rgba[dstRow + x + 3] = buf[srcRow + x + 3]; // A
    }
  }
  const png = encodePng(w, h, rgba);
  const outPath = path.join(OUT_DIR, name + '.png');
  fs.writeFileSync(outPath, png);
  totalBytes += png.length;
  console.log(`OK ${name.padEnd(40)} ${w}x${h} raw=${buf.length} png=${(png.length/1024).toFixed(1)}KB`);
}

// Run with concurrency 6
for (let i = 0; i < WANTED.length; i += 6) {
  await Promise.all(WANTED.slice(i, i + 6).map(decodeOne));
}
console.log(`DONE! Decoded sprites total = ${(totalBytes/1024).toFixed(1)} KB`);
