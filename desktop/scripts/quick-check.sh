#!/usr/bin/env bash
set -euo pipefail

# 桌面端本地轻量快速检查：版本/产品名一致性 + TypeScript 类型检查 + Vitest 单元测试。
# 不执行 npm run tauri build、NSIS 打包或全量 cargo test --workspace（重编译与打包交给 GitHub Actions）。

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DESKTOP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

cd "$DESKTOP_DIR"

if [ ! -d node_modules ]; then
  echo "error: desktop/node_modules not found. Run 'npm ci' in desktop/ first." >&2
  exit 1
fi

echo "[1/3] npm run check:version"
npm run check:version

echo "[2/3] npx tsc --noEmit"
npx tsc --noEmit

echo "[3/3] npx vitest run"
npx vitest run
