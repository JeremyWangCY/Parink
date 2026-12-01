# UIA 控制树与截图调试指南（#23）

Parink 桌面端在 Windows 上通过 WebView2 原生暴露 Windows UI Automation（UIA）树：

- HTML `id` 映射为 UIA `AutomationId`
- `aria-label` 或按钮可见文案映射为 UIA `Name`
- 正式安装包**不开启** CDP `9222` 端口，也不在生产界面内渲染任何调试按钮或浮层

所有稳定标识集中定义在 [`desktop/src/lib/uia.ts`](../desktop/src/lib/uia.ts)，覆盖六大区域：

| 区域 | 根 AutomationId | 关键子控件示例 |
|---|---|---|
| 顶栏 | `parink-topbar` | `parink-topbar-model-trigger`、`parink-topbar-reading-trigger`、`parink-topbar-more-trigger`、`parink-topbar-settings`、`parink-topbar-win-{min,max,close}` |
| 侧栏 | `parink-sidebar` | `parink-sidebar-nav` + `parink-sidebar-nav-{chats,cards,bench,books}`、`parink-sidebar-new-chat`、`parink-sidebar-import-card`、`parink-sidebar-settings`、`parink-sidebar-search`、`parink-sidebar-cards`、`parink-sidebar-chats`、`parink-sidebar-bench`、`parink-sidebar-books` |
| 对话 | `parink-chat` / `parink-chat-empty` | `parink-chat-messages`、`parink-chat-load-older`、`parink-chat-search`、`parink-chat-composer`、`parink-chat-send`、`parink-chat-stop`、`parink-chat-gallery-drawer` |
| Inspector | `parink-inspector` | `parink-inspector-tabs`、`parink-inspector-tab-{state,table}`、`parink-inspector-content`、`parink-inspector-variables`、`parink-inspector-settle-mvu` |
| 设置中心 | `parink-settings` | `parink-settings-nav`、`parink-settings-tab-{models,presets,sheets,illustration,writing,plugins,user,general,backup,usage,about,logs}`、`parink-settings-main`、`parink-settings-close` |
| 工作台 | `parink-workbench` | `parink-workbench-init`、`parink-workbench-resume`、`parink-workbench-restart`、`parink-workbench-steps`、`parink-workbench-step-{id}`、`parink-workbench-save` |

## Windows 本机使用方式

启动 Parink 桌面端（开发态或安装包）后，在仓库根目录执行：

```powershell
# 1. 列出所有已挂载的 parink-* 控件与边界
pwsh -File desktop/scripts/uia-debug.ps1 -Action list

# 2. 导出完整 UIA 控制树 JSON
pwsh -File desktop/scripts/uia-debug.ps1 -Action tree -MaxDepth 8 -OutFile .verify-win/uia-tree.json

# 3. 截取整个 Parink 主窗口（自动拉到前台）
pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -FocusWindow -OutFile .verify-win/main.png

# 4. 按 AutomationId 定位截取子区域
pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -FocusWindow -AutomationId parink-inspector -OutFile .verify-win/inspector.png

# 5. 按 UIA Name 定位截取控件
pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -FocusWindow -Name "设置与 API Key" -OutFile .verify-win/settings-entry.png
```

> 说明：截图结果请放到 `.verify-win/` 或系统临时目录，不要提交到仓库。
