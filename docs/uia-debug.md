# UIA 控制树与截图调试指南（#23）

Parink 桌面端在 Windows 上通过 WebView2 原生暴露 Windows UI Automation（UIA）树：

- HTML `id` 映射为 UIA `AutomationId`
- `aria-label` 或按钮可见文案映射为 UIA `Name`
- 正式安装包**不开启** CDP `9222` 端口，也不在生产界面内渲染任何调试按钮或浮层

所有稳定标识集中定义在 [`desktop/src/lib/uia.ts`](../desktop/src/lib/uia.ts)，覆盖六大区域：

| 区域 | 根 AutomationId | 关键子控件示例 |
|---|---|---|
| 顶栏 | `gorp-topbar` | `gorp-topbar-model-trigger`、`gorp-topbar-reading-trigger`、`gorp-topbar-more-trigger`、`gorp-topbar-settings`、`gorp-topbar-win-{min,max,close}` |
| 侧栏 | `gorp-sidebar` | `gorp-sidebar-new-chat`、`gorp-sidebar-import-card`、`gorp-sidebar-settings`、`gorp-sidebar-worldbooks`、`gorp-sidebar-search`、`gorp-sidebar-cards`、`gorp-sidebar-chats` |
| 对话 | `gorp-chat` / `gorp-chat-empty` | `gorp-chat-messages`、`gorp-chat-load-older`、`gorp-chat-search`、`gorp-chat-composer`、`gorp-chat-send`、`gorp-chat-stop`、`gorp-chat-gallery-drawer` |
| Inspector | `gorp-inspector` | `gorp-inspector-tabs`、`gorp-inspector-tab-{state,table,memory,prompt,card,run}`、`gorp-inspector-content`、`gorp-inspector-variables`、`gorp-inspector-settle-mvu` |
| 设置中心 | `gorp-settings` | `gorp-settings-nav`、`gorp-settings-tab-{models,presets,sheets,illustration,writing,plugins,user,general,usage,gallery,about}`、`gorp-settings-main`、`gorp-settings-close` |
| 工作台 | `gorp-workbench` | `gorp-workbench-init`、`gorp-workbench-resume`、`gorp-workbench-restart`、`gorp-workbench-steps`、`gorp-workbench-step-{id}`、`gorp-workbench-save` |

## Windows 本机使用方式

启动 Parink 桌面端（开发态或安装包）后，在仓库根目录执行：

```powershell
# 1. 列出所有已挂载的 gorp-* 控件与边界
pwsh -File desktop/scripts/uia-debug.ps1 -Action list

# 2. 导出完整 UIA 控制树 JSON
pwsh -File desktop/scripts/uia-debug.ps1 -Action tree -MaxDepth 8 -OutFile .verify-win/uia-tree.json

# 3. 截取整个 Parink 主窗口（自动拉到前台）
pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -FocusWindow -OutFile .verify-win/main.png

# 4. 按 AutomationId 定位截取子区域
pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -FocusWindow -AutomationId gorp-inspector -OutFile .verify-win/inspector.png

# 5. 按 UIA Name 定位截取控件
pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -FocusWindow -Name "设置与 API Key" -OutFile .verify-win/settings-entry.png
```

> 说明：截图结果请放到 `.verify-win/` 或系统临时目录，不要提交到仓库。
