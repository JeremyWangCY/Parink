# 本机 web 桥（浏览器里跑真后端）

Parink 的前端是同一份 React 代码：桌面端跑在 Tauri 窗口里，浏览器里默认只有假数据（`previewMock`）。
打开本机 web 桥后，浏览器里也能用**真实数据**——命令转发到正在运行的桌面端进程，事件走 SSE。

## 启动

```powershell
# 1) 前端构建产物（桥会把它当静态目录）
cd desktop; npm run build          # 产出 desktop/dist

# 2) 带桥启动桌面端
$env:PARINK_WEB_ADDR  = "127.0.0.1:17650"
$env:PARINK_WEB_TOKEN = "<自定义令牌>"
$env:PARINK_WEB_DIST  = "C:\...\Parink\desktop\dist"
.\target\debug\parink-desktop.exe
```

然后浏览器打开 `http://127.0.0.1:17650/?token=<令牌>`（页面会把令牌注入前端，之后刷新不必再带）。
不设 `PARINK_WEB_ADDR` 时桥不启动，桌面端行为不变。

## 托盘

- 关窗**不再退出**，缩到托盘，网页版因此一直可用。
- 托盘左键**双击**：唤起桌面窗口。
- 托盘右键菜单：「在浏览器打开」（用系统默认浏览器打开上面的地址）、「退出 Parink」。

## 端点

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/invoke` | `{"cmd":"list_cards","args":{}}` → `{"ok":true,"data":...}`；失败 `{"ok":false,"error":"..."}` |
| GET | `/api/events` | SSE，转发 `generation` / `parink:log` / `plugin-notice` |
| GET | `/api/health` | 探活 |
| GET | `/*` | 静态文件（SPA 回落 `index.html`） |

`/api/*` 需要令牌（`?token=` 或 `Authorization: Bearer`）；静态资源不校验，否则页面的 `<script>` 取不到。

## 命令分发表

`desktop/src-tauri/src/webserve_dispatch.rs` 由脚本生成，覆盖 `lib.rs` 里 `generate_handler!` 的全部命令：

```bash
python scripts/gen_web_dispatch.py          # 重新生成
python scripts/gen_web_dispatch.py --check  # 校验是否过期（CI 可用）
```

新增命令后必须重跑，否则 web 端会返回「该命令尚未接入 web 桥」。

## 已知边界

- 需要本地文件对话框的功能（导入角色卡、导出 EPUB 选路径）在浏览器里没有原生对话框，暂时会失败；后续可改成上传/下载。
- 密钥仍在桌面端的系统凭据库里，浏览器不接触。
