/**
 * Генератор иконок расширения без внешних зависимостей.
 * Рисует конверт с галочкой в синем скруглённом квадрате и сохраняет PNG
 * размеров 16, 32, 48, 128 в extension/icons/.
 *
 * Запуск: node tools/make-icons.mjs
 */
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const OUT_DIR = path.resolve(__dirname, '..', 'extension', 'icons');

const MASTER = 512;

function clamp(v, min, max) {
  return Math.min(Math.max(v, min), max);
}

function hexToRgb(hex) {
  const n = Number.parseInt(hex.slice(1), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

function mix(a, b, t) {
  return [
    Math.round(a[0] + (b[0] - a[0]) * t),
    Math.round(a[1] + (b[1] - a[1]) * t),
    Math.round(a[2] + (b[2] - a[2]) * t),
  ];
}

// SDF фигуры в нормированных координатах [0, 1].
function sdRoundedRect(x, y, cx, cy, hw, hh, r) {
  const dx = Math.abs(x - cx) - hw + r;
  const dy = Math.abs(y - cy) - hh + r;
  const outside = Math.hypot(Math.max(dx, 0), Math.max(dy, 0));
  const inside = Math.min(Math.max(dx, dy), 0);
  return outside + inside - r;
}

function sdCircle(x, y, cx, cy, r) {
  return Math.hypot(x - cx, y - cy) - r;
}

function sdSegment(x, y, ax, ay, bx, by) {
  const px = x - ax;
  const py = y - ay;
  const dx = bx - ax;
  const dy = by - ay;
  const len2 = dx * dx + dy * dy || 1;
  const t = clamp((px * dx + py * dy) / len2, 0, 1);
  return Math.hypot(px - t * dx, py - t * dy);
}

function renderMaster() {
  const size = MASTER;
  const buffer = new Uint8ClampedArray(size * size * 4);

  const bgTop = hexToRgb('#3b82c4');
  const bgBottom = hexToRgb('#1c4778');
  const white = [255, 255, 255];
  const flapBlue = hexToRgb('#255c99');
  const badgeBlue = hexToRgb('#173c66');
  const softLine = [214, 228, 244];

  // Пиксельная прорисовка через SDF с антиалиасингом.
  for (let py = 0; py < size; py += 1) {
    for (let px = 0; px < size; px += 1) {
      const x = (px + 0.5) / size;
      const y = (py + 0.5) / size;
      const idx = (py * size + px) * 4;
      let r = 0;
      let g = 0;
      let b = 0;
      let a = 0;

      const pxWidth = 1 / size;
      const blend = (sr, sg, sb, sa) => {
        // Обычное альфа-наложение source-over.
        const outA = sa + a * (1 - sa);
        if (outA <= 0) return;
        r = (sr * sa + r * a * (1 - sa)) / outA;
        g = (sg * sa + g * a * (1 - sa)) / outA;
        b = (sb * sa + b * a * (1 - sa)) / outA;
        a = outA;
      };
      const coverage = (sdf) => clamp(0.5 - sdf / pxWidth, 0, 1);

      // Фон: скруглённый квадрат с градиентом.
      const bgSdf = sdRoundedRect(x, y, 0.5, 0.5, 0.47, 0.47, 0.225);
      const bgCov = coverage(bgSdf);
      if (bgCov > 0) {
        const t = clamp((x + y) / 2, 0, 1);
        const [cr, cg, cb] = mix(bgTop, bgBottom, t);
        blend(cr, cg, cb, bgCov);
      }

      // Конверт.
      const envCov = coverage(sdRoundedRect(x, y, 0.5, 0.5, 0.315, 0.225, 0.045));
      if (envCov > 0) blend(white[0], white[1], white[2], envCov);

      // Линия клапана: уголки конверта к центру.
      const flap =
        Math.min(
          sdSegment(x, y, 0.225, 0.315, 0.5, 0.535),
          sdSegment(x, y, 0.775, 0.315, 0.5, 0.535),
        ) - 0.026;
      const flapCov = coverage(flap);
      if (flapCov > 0) blend(flapBlue[0], flapBlue[1], flapBlue[2], flapCov);

      // Нижние сгибы конверта — тонкие линии.
      const fold =
        Math.min(
          sdSegment(x, y, 0.24, 0.69, 0.43, 0.545),
          sdSegment(x, y, 0.76, 0.69, 0.57, 0.545),
        ) - 0.011;
      const foldCov = coverage(fold);
      if (foldCov > 0) blend(softLine[0], softLine[1], softLine[2], foldCov);

      // Бейдж с галочкой в правом нижнем углу.
      const badgeCov = coverage(sdCircle(x, y, 0.745, 0.745, 0.175));
      if (badgeCov > 0) blend(badgeBlue[0], badgeBlue[1], badgeBlue[2], badgeCov);

      const ring =
        Math.abs(sdCircle(x, y, 0.745, 0.745, 0.175)) - 0.018;
      const ringCov = coverage(ring);
      if (ringCov > 0) blend(white[0], white[1], white[2], ringCov * 0.95);

      const check =
        Math.min(
          sdSegment(x, y, 0.665, 0.75, 0.72, 0.805),
          sdSegment(x, y, 0.72, 0.805, 0.835, 0.685),
        ) - 0.027;
      const checkCov = coverage(check);
      if (checkCov > 0) blend(white[0], white[1], white[2], checkCov);

      buffer[idx] = Math.round(r);
      buffer[idx + 1] = Math.round(g);
      buffer[idx + 2] = Math.round(b);
      buffer[idx + 3] = Math.round(a * 255);
    }
  }

  return buffer;
}

function downscale(src, srcSize, dstSize) {
  const factor = srcSize / dstSize;
  const out = new Uint8ClampedArray(dstSize * dstSize * 4);
  for (let y = 0; y < dstSize; y += 1) {
    for (let x = 0; x < dstSize; x += 1) {
      let r = 0;
      let g = 0;
      let b = 0;
      let a = 0;
      let count = 0;
      const y0 = Math.floor(y * factor);
      const x0 = Math.floor(x * factor);
      const y1 = Math.min(srcSize, Math.ceil((y + 1) * factor));
      const x1 = Math.min(srcSize, Math.ceil((x + 1) * factor));
      for (let sy = y0; sy < y1; sy += 1) {
        for (let sx = x0; sx < x1; sx += 1) {
          const i = (sy * srcSize + sx) * 4;
          const sa = src[i + 3] / 255;
          r += src[i] * sa;
          g += src[i + 1] * sa;
          b += src[i + 2] * sa;
          a += sa;
          count += 1;
        }
      }
      const o = (y * dstSize + x) * 4;
      if (a > 0) {
        out[o] = Math.round(r / a);
        out[o + 1] = Math.round(g / a);
        out[o + 2] = Math.round(b / a);
        out[o + 3] = Math.round((a / count) * 255);
      }
    }
  }
  return out;
}

// ---------------------------------------------------------------------------
// Минимальный PNG-энкодер (RGBA, 8 бит, без интерлейса)
// ---------------------------------------------------------------------------

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n += 1) {
    let c = n;
    for (let k = 0; k < 8; k += 1) {
      c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i += 1) {
    c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

function pngChunk(type, data) {
  const typeBuf = Buffer.from(type, 'ascii');
  const lenBuf = Buffer.alloc(4);
  lenBuf.writeUInt32BE(data.length, 0);
  const crcBuf = Buffer.alloc(4);
  crcBuf.writeUInt32BE(crc32(Buffer.concat([typeBuf, data])), 0);
  return Buffer.concat([lenBuf, typeBuf, data, crcBuf]);
}

function encodePng(rgba, width, height) {
  const stride = width * 4;
  const raw = Buffer.alloc((stride + 1) * height);
  for (let y = 0; y < height; y += 1) {
    raw[y * (stride + 1)] = 0; // фильтр None
    Buffer.from(rgba.buffer, rgba.byteOffset + y * stride, stride).copy(
      raw,
      y * (stride + 1) + 1,
    );
  }

  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;

  const signature = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const idat = zlib.deflateSync(raw, { level: 9 });

  return Buffer.concat([
    signature,
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', idat),
    pngChunk('IEND', Buffer.alloc(0)),
  ]);
}

function main() {
  fs.mkdirSync(OUT_DIR, { recursive: true });
  const master = renderMaster();
  for (const size of [128, 48, 32, 16]) {
    const data = downscale(master, MASTER, size);
    const png = encodePng(data, size, size);
    const file = path.join(OUT_DIR, `icon${size}.png`);
    fs.writeFileSync(file, png);
    console.log(`создано ${path.relative(process.cwd(), file)} (${png.length} байт)`);
  }
}

main();
