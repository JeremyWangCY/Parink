# Parink 0.4 发版门禁清单

> 执行人：守关。**Parink 到本地提交为止，不 push、不打 tag、不发版。**
> 基线：`13e6b20`，当前 tag `v0.3.5`，六处版本号均为 `0.3.5`。
> 目标：12-03 02:00 前本地修完并提交 → 我跑门禁 → PASS 后我推送并发 0.4。

## 0. 一句话判定

**PASS 才动网络。** 任一自动门禁非 0、走查有 P0/P1、隐私扫描命中、版本不一致、CI 未绿 → 停在本地，列问题清单退回。

---

## A. 前置条件（Parink 交付时必须满足）

| # | 条件 | 核对命令 | 期望 |
|---|---|---|---|
| A1 | 工作树干净（除版本/变更记录） | `git status --short` | 无 `M` 的业务代码、无未跟踪源码 |
| A2 | 记录待发 SHA | `git rev-parse HEAD` | 我按这个 SHA 跑，不看工作区 |
| A3 | 版本号 0.4.0，六处一致 | `cd desktop && npm run check:version` | 输出「版本 / 产品名一致：Parink 0.4.0」 |
| A4 | `AboutPanel.tsx` 不写死版本 | 同上（脚本会报） | 无 hardcoded 提示 |
| A5 | `CHANGELOG.md` 有 `## [0.4.0] — 2026-12-03` | 人工看 | 段落存在、`[Unreleased]` 已清空 |
| A6 | `ts-rs` 绑定无漂移 | `git status desktop/src/generated/bindings` | 无改动，或已随本次提交 |

**版本六处**（唯一来源 `desktop/src-tauri/tauri.conf.json`）：`tauri.conf.json` / `desktop/package.json` / `desktop/package-lock.json`（`version` + `packages[""].version` 两处）/ `desktop/src-tauri/Cargo.toml` / `core/Cargo.toml` / `Cargo.lock`（`parink-desktop`、`parink-core`）。

---

## B. 自动门禁（我逐条跑，记录真实输出）

| # | 命令 | 通过标准 | 备注 |
|---|---|---|---|
| B1 | `cd desktop && npm run check` | 退出 0；含 check:version + biome lint + `tsc --noEmit` + `vitest run` | 记录用例总数 |
| B2 | `cargo fmt --all -- --check` | 0 diff | |
| B3 | `cargo clippy --workspace --all-targets -- -D warnings` | 0 warning | |
| B4 | `cargo test --workspace` | 0 failed，记录 passed / ignored | 需要真模型的用例走 `#[ignore]`，数量要与上次一致，不能"变绿靠新增 ignore" |
| B5 | `cargo build -p parink-desktop` | 链接通过 | AGENTS 要求：单跑 `--lib` 会漏 `bin` 链接错误 |
| B6 | `cd desktop && npm run build` | `tsc` + `vite build` 成功，产出 `dist/` | |
| B7 | `git diff --exit-code desktop/src/generated/bindings` | 无漂移 | 同 CI |
| B8 | `cd desktop && npm run tauri build` | 产出 `target/release/bundle/nsis/Parink_0.4.0_x64-setup.exe` | 名字由 productName+version 拼，CI 会校验 |
| B9 | 安装包体积与上次对比 | 波动 <20% | 异常先查是不是误打了 debug/未压缩资源 |

**B8 若本机打包超时**：允许 CI 产物为准，但必须等到 `desktop.yml` 的 `release` job 绿，且安装包名与版本核对通过。

---

## C. 走查（我跑，两档视口）

依据 `docs/ui-acceptance-0.4.md`，桌面 1440×900 + 移动 390×844。

| # | 项目 | 通过标准 |
|---|---|---|
| C1 | 控制台 | 全动线 `error` + `unhandledrejection` + `console.error` = 0 |
| C2 | 横向溢出 | 两档 `scrollWidth == clientWidth` |
| C3 | 非内容页纵向滚动 | `scrollHeight == innerHeight`（库/列表/设置/抽屉/菜单/工作台） |
| C4 | 字号层级 | 渲染去重 ≤4（12/14/16/24），`styles/*.css` 硬编码 `font-size:px` = 0 |
| C5 | 触控热区 | 390 视口所有可点元素 ≥44×44，相邻间距 ≥8 |
| C6 | P1 三项 | `ui-acceptance-0.4.md` 第 1–3 节的判定全过 |
| C7 | 动线 10 条 | 库 → 对话列表 → 对话页 → 工作台（4 tab）→ 设置中心 → 卡片工坊 → 移动四分区 → 左上抽屉 → 卡级设置 → 移动工作台 |
| C8 | history.back | 打开 n 层 back n 次逐层回退，不跳层不白屏 |
| C9 | 双端一致性 | 步骤名、标签、空态、按钮文案双端一致（AGENTS 硬要求） |
| C10 | 视觉 [[ui]] | 单一主强调色、无发光/玻璃拟态/卡片套卡片、零废话文案 |

**证据**：每页改前/改后各一张，存 `private/release-0.4-<date>/`（`private/` 已 gitignore，不入库）。报告第一行给 PASS/FAIL。

---

## D. 隐私与清理扫描（团队规矩：不过这一关不许上传）

| # | 检查 | 命令 / 方式 |
|---|---|---|
| D1 | 密钥 / token / cookie | `git grep -nEi "api[_-]?key|secret|token|bearer|cookie|sk-[a-z0-9]{10}" <SHA>` |
| D2 | 邮箱 / 手机号 | 正则扫 `@` 域名 + `1[3-9]\d{9}` |
| D3 | 本机路径含用户名 | `git grep -nE "[A-Z]:\\\\Users\\\\[A-Za-z0-9]+"` |
| D4 | 私钥 / 证书 | `BEGIN (RSA|OPENSSH|EC|PRIVATE) KEY`、`*.pem`、`*.p12`、`*.jks` |
| D5 | 私有产物与笔记 | `private/`、`exports/`、`.env*`、日志、临时抓包未入库 |
| D6 | 个人账号名 / 本机配置残留 | 扫 `git ls-files` 里有无 `settings.json`、`*.local`、`*.db`、`*.log` |
| D7 | `.gitignore` 覆盖 | `private/`、`exports/` 已忽略（`.gitignore:62-63`） |

**命中即停**，不在提交里做遮掩式删除，交由 Parink 改。

---

## E. 网络动作（只有我执行，顺序固定）

1. `git tag -a v0.4.0 -m "Parink 0.4.0"` → `git push origin main` → `git push origin v0.4.0`
2. 等 `desktop.yml`：`tsc` / `vitest` / `cargo-test` / `release` 四 job 全绿；安装包名 `Parink_0.4.0_x64-setup.exe`，artifact `Parink-0.4.0-windows-x64`
3. 等 `android.yml`（tag 触发）：四个签名 secret 齐备、APK 名含 `0.4.0`
4. `gh release create v0.4.0 --title "Parink 0.4.0" --notes-file <notes>`，附 NSIS 安装包与 APK
5. Release 正文写：版本、变更摘要（对齐 CHANGELOG）、安装包 sha256、已知事项（P2 未修项）、平台要求
6. 发完回读 `gh release view v0.4.0` 核对资产名与 tag 指向 SHA

---

## F. 失败与回滚

- 门禁失败：不打 tag、不推送，列 文件:行 + 复现 + 期望 + 建议改法，退回 Parink。
- tag 已推但 CI 红：不删 tag、不改写历史；Release 不要创建；修完打 `v0.4.1`。
- Release 已发但发现严重问题：`gh release edit v0.4.0 --prerelease` 降级并在正文顶部加警示，不回滚 main（用 revert commit）。

---

## G. 倒排时间（12-03 02:00 发版）

| 时间 | 谁 | 做什么 |
|---|---|---|
| 01:20 | Parink | 本地提交完成，回报 SHA + 自测输出 |
| 01:20–01:45 | 守关 | A 段核对 + B 段自动门禁（B4/B8 最长） |
| 01:45–01:55 | 守关 | C 段双档走查 + D 段隐私扫描 |
| 01:55 | 守关 | 出 PASS/FAIL 报告 |
| 01:55–02:05 | 守关 | tag + push + 盯 CI + Release |

**风险点**：B4 `cargo test --workspace` 本机约 8–12 分钟，B8 `tauri build` 首次可能 15 分钟以上；01:20 才交 SHA 会挤压走查时间。建议 Parink 01:00 先交一版可跑 SHA，我提前跑 B 段，最后只补跑改动部分。
