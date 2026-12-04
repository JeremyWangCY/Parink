#!/usr/bin/env node
/**
 * 字号层级护栏：正文 UI 只允许 4 级（24 / 16 / 14 / 12），必须走 `--fs-*` token。
 *
 * 走查 P1-2 的根因是 96 处 `font-size: <n>px` 绕过 token，实际渲染出 13 级字号。
 * 这里卡住回归：`desktop/src/styles/*.css` 里不允许出现 `font-size: <数字>px`；
 * `desktop/src` 下的内联样式同理（阅读器字号是用户偏好，见 ALLOW）。
 *
 * 极少数值不是 UI 层级，而是平台硬约束（如 iOS 聚焦放大门槛）或单点装饰字号，
 * 用行尾 `font-scale-allow: 理由` 注释逐行豁免，不要整文件放行。
 *
 * 用法：node scripts/check-font-scale.mjs
 */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const desktop = fileURLToPath(new URL('..', import.meta.url));
const src = `${desktop}src`;

/** 阅读器字号是用户可调偏好（A+ / A−），不是 UI 层级，允许内联数字。 */
const ALLOW = ['App.tsx', 'TopBar.tsx'];

const TOKENS = new Set(['--fs-display', '--fs-title', '--fs-body', '--fs-help']);

/** 行级豁免标记：命中该标记的行不参与检查，必须写清理由。 */
const LINE_ALLOW = /font-scale-allow:\s*\S/;

const problems = [];

function walk(dir) {
  for (const entry of readdirSync(dir)) {
    const path = `${dir}${entry}`;
    if (statSync(path).isDirectory()) walk(`${path}/`);
    else if (path.endsWith('.css') || path.endsWith('.tsx') || path.endsWith('.ts')) check(path);
  }
}

function check(path) {
  const rel = path.slice(src.length);
  const isCss = path.endsWith('.css');
  if (!isCss && (rel.includes('.test.') || ALLOW.some((name) => rel.endsWith(name)))) return;
  const lines = readFileSync(path, 'utf8').split(/\r?\n/);
  lines.forEach((line, index) => {
    if (LINE_ALLOW.test(line)) return;
    const cssHit = line.match(/font-size:\s*([0-9.]+)px/g);
    const inlineHit = !isCss ? line.match(/fontSize:\s*['"]?([0-9.]+)/g) : null;
    const hits = cssHit ?? inlineHit;
    if (hits) problems.push(`${rel}:${index + 1} ${hits.join(' ')}`);
  });
}

walk(`${src}/styles/`);
walk(`${src}/components/`);
for (const file of readdirSync(src)) {
  if (file.endsWith('.tsx') || file.endsWith('.ts')) check(`${src}/${file}`);
}

if (problems.length > 0) {
  console.error(`字号必须只用 ${[...TOKENS].join(' / ')}，以下 ${problems.length} 处绕过 token：`);
  for (const problem of problems) console.error(`  ${problem}`);
  process.exit(1);
}

console.log('字号层级检查通过：正文 UI 只用了 --fs-display / --fs-title / --fs-body / --fs-help。');
