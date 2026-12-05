import { mkdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

/**
 * esbuild 在输入超过 1MB 时会把内容写到 os.tmpdir() 的临时文件，再由 esbuild 子进程删除。
 * 本机系统 Temp 目录的 ACL 会让那一步删除失败（`remove ...: Access is denied.`，构建直接中断），
 * 而仓库内目录正常。所以 Windows 上把构建期临时目录固定到仓库内，绕开系统 Temp 的访问控制。
 * 目录已被 .gitignore 的 `.tmp/` 覆盖，不污染仓库；macOS / Linux 保持系统默认。
 */
if (process.platform === 'win32') {
  const repoTemp = fileURLToPath(new URL('../.tmp/temp', import.meta.url));
  try {
    mkdirSync(repoTemp, { recursive: true });
    process.env.TMP = repoTemp;
    process.env.TEMP = repoTemp;
  } catch {
    // 建不出来就退回系统 Temp，交给 esbuild 自己报错，不在这里吞掉构建。
  }
}

/** 版本号只认 tauri.conf.json，安装包、关于页、CI 产物名都从这一个值派生。 */
const tauriConfig = JSON.parse(
  readFileSync(fileURLToPath(new URL('./src-tauri/tauri.conf.json', import.meta.url)), 'utf8'),
) as { version?: string };

if (!tauriConfig.version) throw new Error('src-tauri/tauri.conf.json 缺少 version');

export default defineConfig({
  plugins: [react()],
  clearScreen: false,
  server: { port: 1420, strictPort: true },
  envPrefix: ['VITE_', 'TAURI_'],
  define: {
    __APP_VERSION__: JSON.stringify(tauriConfig.version),
  },
  build: { target: 'es2022', chunkSizeWarningLimit: 600 },
});
