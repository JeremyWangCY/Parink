#!/usr/bin/env node
/**
 * 应用图标生成（唯一入口，幂等）。
 *
 * 唯一来源：`desktop/app-icon.svg`（主标 A：满幅实底 P·句点）。
 * 生成物：
 *   - `src-tauri/icons/**`：桌面全档（多尺寸 PNG + `icon.ico` + `icon.icns` + Windows Store 图）
 *   - `src-tauri/gen/android/.../res`：Android 三件套（66dp 安全圆内的前景 + 深底背景 + monochrome 层）
 *
 * 用法：`npm run icons`
 * Android 部分需要先生成原生工程（`npx tauri android init`），未生成时只更新桌面图标并给出提示。
 */
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { Resvg } from '@resvg/resvg-js';

const desktop = fileURLToPath(new URL('..', import.meta.url)).replace(/[\\/]+$/, '');
const masterSvgPath = join(desktop, 'app-icon.svg');
const iconsDir = join(desktop, 'src-tauri', 'icons');
const androidResDir = join(desktop, 'src-tauri', 'gen', 'android', 'app', 'src', 'main', 'res');

/** 调色板唯一来源：底 / 字 / 点。出现第四种颜色即视为源文件被改动，直接失败。 */
const PALETTE = { bg: '#171A14', mark: '#B5CDA5', dot: '#D6B47A' };
const MONO = '#FFFFFF';
const CANVAS = 1024;
/**
 * Android 自适应图标前景：108dp 画布里只有中间 66dp 直径的圆是安全区，系统遮罩（圆形/圆角）
 * 会把外侧裁掉，且各启动器会按 108/72 放大显示。判断依据必须是字形的**外接圆**，不是外接矩形：
 * 只要外接圆直径 ≤ 66/108 画布，任何遮罩都切不到笔画。
 */
const SAFE_ZONE_RATIO = 66 / 108;
/** 主标满幅比例（`app-icon.svg` 里字形组的 `scale(4.0)`），量出外接圆后按安全圆等比回缩。 */
const MASTER_GLYPH_SCALE = 4;

/** 桌面全档：文件名 → 边长。与 Tauri 默认输出集合一致，另加 1024 的 `icon.png`。 */
const DESKTOP_ICONS = [
  ['icon.png', 1024],
  ['32x32.png', 32],
  ['64x64.png', 64],
  ['128x128.png', 128],
  ['128x128@2x.png', 256],
  ['StoreLogo.png', 50],
  ['Square30x30Logo.png', 30],
  ['Square44x44Logo.png', 44],
  ['Square71x71Logo.png', 71],
  ['Square89x89Logo.png', 89],
  ['Square107x107Logo.png', 107],
  ['Square142x142Logo.png', 142],
  ['Square150x150Logo.png', 150],
  ['Square284x284Logo.png', 284],
  ['Square310x310Logo.png', 310],
];

/** Windows `icon.ico`：五档，覆盖任务栏（16/24）、资源管理器（32/48）与安装包（256）。 */
const ICO_SIZES = [16, 24, 32, 48, 256];

/** macOS `icon.icns`：只需 PNG 承载的现代类型，每档 1x/2x 都写。 */
const ICNS_TYPES = [
  ['ic11', 32],
  ['ic12', 64],
  ['ic07', 128],
  ['ic08', 256],
  ['ic13', 256],
  ['ic09', 512],
  ['ic14', 512],
  ['ic10', 1024],
];

/** Android 密度档：legacy 图标 48dp，自适应图标的背景/前景 108dp。 */
const ANDROID_DENSITIES = [
  ['mdpi', 1],
  ['hdpi', 1.5],
  ['xhdpi', 2],
  ['xxhdpi', 3],
  ['xxxhdpi', 4],
];

const problems = [];
const note = (message) => {
  problems.push(message);
  console.error(`[apply-icons] ${message}`);
};

let written = 0;
let removed = 0;

const writeIfChanged = (file, data) => {
  const bytes = Buffer.isBuffer(data) ? data : Buffer.from(data, 'utf8');
  if (existsSync(file) && readFileSync(file).equals(bytes)) return false;
  mkdirSync(dirname(file), { recursive: true });
  writeFileSync(file, bytes);
  written += 1;
  return true;
};

const removeIfExists = (path) => {
  if (!existsSync(path)) return;
  rmSync(path, { recursive: true, force: true });
  removed += 1;
};

const svgDoc = (inner) =>
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="1024" height="1024" role="img" aria-labelledby="t">\n  <title id="t">Parink</title>\n  ${inner}\n</svg>\n`;

const wrapGlyph = (scale, inner) =>
  `<g transform="translate(512 512) scale(${scale}) translate(-128 -128)">${inner.trim()}</g>`;

const raster = (svg, size) => {
  const image = new Resvg(svg, { fitTo: { mode: 'width', value: size } }).render();
  return { width: image.width, height: image.height, pixels: image.pixels, png: image.asPng() };
};

const alphaAt = ({ width, pixels }, x, y) => pixels[(y * width + x) * 4 + 3];

const alphaBox = ({ width, height, pixels }, threshold = 8) => {
  let minX = width;
  let minY = height;
  let maxX = -1;
  let maxY = -1;
  for (let y = 0; y < height; y += 1) {
    for (let x = 0; x < width; x += 1) {
      if (pixels[(y * width + x) * 4 + 3] <= threshold) continue;
      if (x < minX) minX = x;
      if (x > maxX) maxX = x;
      if (y < minY) minY = y;
      if (y > maxY) maxY = y;
    }
  }
  return { minX, minY, maxX, maxY, width: maxX - minX + 1, height: maxY - minY + 1 };
};

const paletteHits = ({ pixels }) => {
  const hits = { [PALETTE.bg]: 0, [PALETTE.mark]: 0, [PALETTE.dot]: 0 };
  for (let index = 0; index < pixels.length; index += 4) {
    if (pixels[index + 3] === 0) continue;
    const hex = `#${[0, 1, 2].map((c) => pixels[index + c].toString(16).padStart(2, '0')).join('')}`.toUpperCase();
    if (hex in hits) hits[hex] += 1;
  }
  return hits;
};

/** 源文件护栏：只允许调色板内三种颜色，且必须是满幅实底（圆角交给系统）。 */
const readMaster = () => {
  const svg = readFileSync(masterSvgPath, 'utf8');
  const fills = new Set([...svg.matchAll(/fill="(#[0-9A-Fa-f]{6})"/g)].map((match) => match[1].toUpperCase()));
  const allowed = new Set([PALETTE.bg, PALETTE.mark, PALETTE.dot, MONO]);
  for (const fill of fills) {
    if (!allowed.has(fill)) note(`${masterSvgPath} 出现调色板外的颜色 ${fill}`);
  }
  if (!fills.has(PALETTE.bg) || !fills.has(PALETTE.mark) || !fills.has(PALETTE.dot)) {
    note(`${masterSvgPath} 缺少调色板颜色（需要 ${PALETTE.bg} / ${PALETTE.mark} / ${PALETTE.dot}）`);
  }
  if (/\srx=/.test(svg)) note(`${masterSvgPath} 出现了 rx 圆角：主标必须是满幅实底，圆角由系统裁切`);
  if (!svg.includes('viewBox="0 0 1024 1024"')) note(`${masterSvgPath} 画布不是 1024x1024`);
  const glyph = svg.match(/<g[^>]*>([\s\S]*?)<\/g>/);
  if (!glyph) note(`${masterSvgPath} 找不到承字的 <g> 分组`);
  return { svg, glyph: glyph ? glyph[1] : '' };
};

/** ICO 容器：每个条目录一段 PNG（Vista 起支持），顺序即尺寸升序。 */
const buildIco = (entries) => {
  const header = Buffer.alloc(6);
  header.writeUInt16LE(0, 0);
  header.writeUInt16LE(1, 2);
  header.writeUInt16LE(entries.length, 4);
  const directory = Buffer.alloc(16 * entries.length);
  let offset = header.length + directory.length;
  entries.forEach(({ size, png }, index) => {
    const at = index * 16;
    directory.writeUInt8(size >= 256 ? 0 : size, at);
    directory.writeUInt8(size >= 256 ? 0 : size, at + 1);
    directory.writeUInt8(0, at + 2);
    directory.writeUInt8(0, at + 3);
    directory.writeUInt16LE(1, at + 4);
    directory.writeUInt16LE(32, at + 6);
    directory.writeUInt32LE(png.length, at + 8);
    directory.writeUInt32LE(offset, at + 12);
    offset += png.length;
  });
  return Buffer.concat([header, directory, ...entries.map((entry) => entry.png)]);
};

/** ICNS 容器：直接内嵌 PNG 资源块，长度字段含 8 字节块头。 */
const buildIcns = (entries) => {
  const blocks = entries.map(({ type, png }) => {
    const head = Buffer.alloc(8);
    head.write(type, 0, 4, 'latin1');
    head.writeUInt32BE(8 + png.length, 4);
    return Buffer.concat([head, png]);
  });
  const body = Buffer.concat(blocks);
  const head = Buffer.alloc(8);
  head.write('icns', 0, 4, 'latin1');
  head.writeUInt32BE(8 + body.length, 4);
  return Buffer.concat([head, body]);
};

const readIcoSizes = (file) => {
  const bytes = readFileSync(file);
  const count = bytes.readUInt16LE(4);
  const sizes = [];
  for (let index = 0; index < count; index += 1) {
    const at = 6 + index * 16;
    sizes.push(bytes.readUInt8(at) === 0 ? 256 : bytes.readUInt8(at));
  }
  return sizes;
};

const readIcnsTypes = (file) => {
  const bytes = readFileSync(file);
  const types = [];
  for (let offset = 8; offset + 8 <= bytes.length; ) {
    const type = bytes.toString('latin1', offset, offset + 4);
    const length = bytes.readUInt32BE(offset + 4);
    if (length < 8) break;
    types.push(type);
    offset += length;
  }
  return types;
};

const main = () => {
  const { svg: master, glyph } = readMaster();
  if (problems.length > 0) return;

  // 同一尺寸只栅格化一次，桌面与 Android 共用。
  const cache = new Map();
  const render = (svg, size) => {
    const key = `${size}\u0000${svg}`;
    if (!cache.has(key)) cache.set(key, raster(svg, size));
    return cache.get(key);
  };

  // 全幅主标：满幅实底，四角必须先是不透明的底，否则系统遮罩会露出白边。
  const full = render(master, CANVAS);
  const hits = paletteHits(full);
  for (const [color, count] of Object.entries(hits)) {
    if (count === 0) note(`主标 1024 渲染结果缺少 ${color}`);
  }
  for (const [x, y] of [[0, 0], [CANVAS - 1, 0], [0, CANVAS - 1], [CANVAS - 1, CANVAS - 1]]) {
    if (alphaAt(full, x, y) !== 255) note(`主标 1024 渲染结果四角不透明失败（${x},${y}）`);
  }

  // 前景缩放由实测外接圆直径反推，安全圆直径变化时自动跟随，不留手调常数。
  const safeLimit = Math.floor(CANVAS * SAFE_ZONE_RATIO);
  const glyphSvg = (scale) => svgDoc(wrapGlyph(scale, glyph));
  const glyphDiagonal = (scale) => {
    const box = alphaBox(render(glyphSvg(scale), CANVAS));
    return { box, diagonal: Math.hypot(box.width, box.height) };
  };
  const probe = glyphDiagonal(MASTER_GLYPH_SCALE);
  let foregroundScale = MASTER_GLYPH_SCALE * safeLimit / probe.diagonal;
  // 栅格化后 bbox 会按像素量化，等比回缩可能差零点几个像素，按实测值小幅收敛到安全圆内。
  while (glyphDiagonal(foregroundScale).diagonal > safeLimit) foregroundScale *= 0.995;
  foregroundScale = Math.round(foregroundScale * 10000) / 10000;
  const foreground = glyphSvg(foregroundScale);
  const monochrome = svgDoc(wrapGlyph(foregroundScale, glyph.replace(/fill="#[0-9A-Fa-f]{6}"/g, `fill="${MONO}"`)));
  const roundSource = svgDoc(
    `<defs><clipPath id="round"><circle cx="512" cy="512" r="512"/></clipPath></defs><g clip-path="url(#round)">${master.replace(
      /^[\s\S]*?<svg[^>]*>|<\/svg>\s*$/g,
      '',
    )}</g>`,
  );

  // 桌面全档
  for (const [name, size] of DESKTOP_ICONS) {
    writeIfChanged(join(iconsDir, name), render(master, size).png);
  }
  writeIfChanged(join(iconsDir, 'icon.ico'), buildIco(ICO_SIZES.map((size) => ({ size, png: render(master, size).png }))));
  writeIfChanged(
    join(iconsDir, 'icon.icns'),
    buildIcns(ICNS_TYPES.map(([type, size]) => ({ type, png: render(master, size).png }))),
  );

  // 仓库只发 Windows 桌面 + Android，`tauri icon` 之类的工具可能留下 ios/android 子目录，统一清掉。
  for (const stale of ['ios', 'android']) removeIfExists(join(iconsDir, stale));

  const icoSizes = readIcoSizes(join(iconsDir, 'icon.ico'));
  const missingIco = ICO_SIZES.filter((size) => !icoSizes.includes(size));
  if (missingIco.length > 0) note(`icon.ico 缺少尺寸 ${missingIco.join(',')}`);

  // Android 三件套
  const androidReady = existsSync(androidResDir);
  if (androidReady) {
    const probe = render(foreground, CANVAS);
    const box = alphaBox(probe);
    const diagonal = Math.hypot(box.width, box.height);
    if (diagonal > safeLimit) {
      note(`Android 前景外接圆超出 66dp 安全圆：${box.width}x${box.height}（外接圆 ${diagonal.toFixed(1)}px）> ${safeLimit}px`);
    }
    for (const [x, y] of [[0, 0], [probe.width - 1, 0], [0, probe.height - 1], [probe.width - 1, probe.height - 1]]) {
      if (alphaAt(probe, x, y) !== 0) note(`Android 前景四角不透明（${x},${y}）：遮罩下会露出底图`);
    }

    for (const [density, scale] of ANDROID_DENSITIES) {
      const dir = join(androidResDir, `mipmap-${density}`);
      const legacy = Math.round(48 * scale);
      const adaptive = Math.round(108 * scale);
      writeIfChanged(join(dir, 'ic_launcher.png'), render(master, legacy).png);
      writeIfChanged(join(dir, 'ic_launcher_round.png'), render(roundSource, legacy).png);
      writeIfChanged(join(dir, 'ic_launcher_foreground.png'), render(foreground, adaptive).png);
      writeIfChanged(join(dir, 'ic_launcher_monochrome.png'), render(monochrome, adaptive).png);
      // `tauri icon` 早期版本会留下整块位图背景；背景改回纯色资源后不再需要。
      removeIfExists(join(dir, 'ic_launcher_background.png'));
    }

    // 背景从 #FFFFFF 换成主标底色：旧值是白，圆形/圆角遮罩会把圆角方块外的白边露出来。
    writeIfChanged(
      join(androidResDir, 'values', 'ic_launcher_background.xml'),
      `<?xml version="1.0" encoding="utf-8"?>\n<resources>\n  <color name="ic_launcher_background">${PALETTE.bg}</color>\n</resources>\n`,
    );
    writeIfChanged(
      join(androidResDir, 'mipmap-anydpi-v26', 'ic_launcher.xml'),
      `<?xml version="1.0" encoding="utf-8"?>\n<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n  <background android:drawable="@color/ic_launcher_background"/>\n  <foreground android:drawable="@mipmap/ic_launcher_foreground"/>\n  <monochrome android:drawable="@mipmap/ic_launcher_monochrome"/>\n</adaptive-icon>\n`,
    );
    // 模板残留的绿色 Android 矢量（#3DDC84）不在调色板内，也已被上面的 xml 取代。
    removeIfExists(join(androidResDir, 'drawable', 'ic_launcher_background.xml'));
    removeIfExists(join(androidResDir, 'drawable-v24', 'ic_launcher_foreground.xml'));
  }

  console.log(`[apply-icons] 桌面 icon.png ${CANVAS}px，ico ${icoSizes.join('/')}，icns ${readIcnsTypes(join(iconsDir, 'icon.icns')).join(' ')}`);
  if (androidReady) {
    const final = glyphDiagonal(foregroundScale);
    console.log(
      `[apply-icons] Android 前景缩放 ${foregroundScale}（外接 ${final.box.width}x${final.box.height}，外接圆 ${final.diagonal.toFixed(1)}px ≤ 安全圆 ${safeLimit}px），monochrome 已写入，背景 ${PALETTE.bg}`,
    );
  } else {
    console.log(`[apply-icons] 未找到 Android 原生工程（${androidResDir}），跳过三件套；需要时先跑 npx tauri android init`);
  }
  console.log(`[apply-icons] 写入 ${written} 个文件，清理 ${removed} 个陈旧文件`);
};

main();
if (problems.length > 0) process.exit(1);
