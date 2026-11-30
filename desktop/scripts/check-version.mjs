#!/usr/bin/env node
/**
 * 版本号 / 产品名一致性护栏。
 *
 * 将唯一来源钉在 `desktop/src-tauri/tauri.conf.json`，其余文件必须与它一致，CI 与本地统一执行。
 *
 * 用法：node scripts/check-version.mjs
 */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const desktop = fileURLToPath(new URL('..', import.meta.url));
const repo = fileURLToPath(new URL('../..', import.meta.url));

const read = (path) => readFileSync(path, 'utf8');
const readJson = (path) => JSON.parse(read(path));

const conf = readJson(`${desktop}src-tauri/tauri.conf.json`);
const version = conf.version;
const productName = conf.productName;

const problems = [];
const check = (label, actual, expected) => {
  if (actual !== expected) problems.push(`${label} = ${JSON.stringify(actual)}，应为 ${JSON.stringify(expected)}`);
};

if (!version) problems.push('src-tauri/tauri.conf.json 缺少 version');
if (!productName) problems.push('src-tauri/tauri.conf.json 缺少 productName');

if (version && productName) {
  check('tauri.conf.json productName', productName, 'Parink');
  check('窗口标题 app.windows[0].title', conf.app?.windows?.[0]?.title, productName);
  check('bundle.publisher', conf.bundle?.publisher, productName);

  check('package.json version', readJson(`${desktop}package.json`).version, version);
  const lock = readJson(`${desktop}package-lock.json`);
  check('package-lock.json version', lock.version, version);
  check('package-lock.json packages[""].version', lock.packages?.['']?.version, version);

  const cargo = read(`${desktop}src-tauri/Cargo.toml`);
  const cargoVersion = cargo.match(/^version\s*=\s*"([^"]+)"/m)?.[1];
  check('src-tauri/Cargo.toml version', cargoVersion, version);
  const coreCargo = read(`${repo}core/Cargo.toml`);
  check('core/Cargo.toml version', coreCargo.match(/^version\s*=\s*"([^"]+)"/m)?.[1], version);

  const workspaceLock = read(`${repo}Cargo.lock`);
  const lockVersions = [...workspaceLock.matchAll(/name = "(parink-desktop|parink-core)"\r?\nversion = "([^"]+)"/g)]
    .map(([, name, value]) => [name, value]);
  if (lockVersions.length !== 2) problems.push(`Cargo.lock 里没找到 parink-desktop / parink-core 的版本（找到 ${lockVersions.length} 个）`);
  for (const [name, value] of lockVersions) check(`Cargo.lock ${name} version`, value, version);

  // 关于页兜底值来自 vite define，不允许再写死字符串。
  const about = read(`${desktop}src/components/settings/AboutPanel.tsx`);
  const hardcoded = about.match(/const \[version, setVersion\] = useState\('([^']+)'\)/);
  if (hardcoded) problems.push(`AboutPanel.tsx 关于页把版本写死成 '${hardcoded[1]}'，应改用 lib/version.ts 的 APP_VERSION`);

  const html = read(`${desktop}index.html`);
  const htmlTitle = html.match(/<title>([^<]+)<\/title>/)?.[1];
  check('index.html <title>', htmlTitle, productName);
}

if (problems.length) {
  console.error(`版本 / 产品名不一致（唯一来源 desktop/src-tauri/tauri.conf.json = ${version} / ${productName}）：`);
  for (const problem of problems) console.error(`  - ${problem}`);
  process.exit(1);
}

console.log(`版本 / 产品名一致：${productName} ${version}`);
