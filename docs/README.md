# 文档索引

按读者分三组。只想把 Parink 装上用的，看根目录 [README](../README.md) 的「下载」即可；这里往下都是拆细节的文档。

## 用 Parink

- [README · 下载与兼容性矩阵](../README.md)：装哪个包、要什么系统、能不能直接搬酒馆的卡与预设
- 术语：[GLOSSARY.md](../GLOSSARY.md)
- 变更记录：[CHANGELOG.md](../CHANGELOG.md)
- 应用标识迁移（`dev.gorp.desktop` → `dev.parink.app`）：[identifier-migration.md](identifier-migration.md)

## 做插件

- [插件开发指南（SDK v2）](PLUGIN_SDK.md)
- [插件 API 类型定义](parink-plugin.d.ts)
- [示例插件](examples/plugins/)：`text-polisher.js` / `rpg-status-hud.js` / `script-engine-example.js`

## 改 Parink

先读 [桌面优先架构](architecture/desktop-first.md)：它解释了为什么代码里到处还是 `gorp`（数据目录与旧库文件名是兼容锚点，不是漏改）。

- 架构与边界：[architecture/desktop-first.md](architecture/desktop-first.md)、[sandbox-boundary.md](sandbox-boundary.md)
- 构建与发布：[ci.md](ci.md)、[release-android.md](release-android.md)
- 调试：[uia-debug.md](uia-debug.md)（Windows UIA 走查）、[web-bridge.md](web-bridge.md)（桌面进程内 web 桥，浏览器里用真实数据调试）
- Agent 协作：[agents/issue-tracker.md](agents/issue-tracker.md)、[agents/domain.md](agents/domain.md)

## 本地素材（不入库）

竞品与社区调研放在仓库外的 `private/research/`，`.gitignore` 已覆盖 `private/`，不随公开仓库分发。
