import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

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
  build: { target: 'es2022', chunkSizeWarningLimit: 1000 },
});
