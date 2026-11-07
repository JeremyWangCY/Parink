# 隐私说明

GoRP 没有账号、没有服务器、不收集统计数据。所有对话、角色卡、世界书、记录表、插图、
设置都只存在本机应用私有目录（`filesDir`），`AndroidManifest.xml` 里 `allowBackup="false"`，
系统备份和云端同步都不会带走这些数据。卸载应用即全部删除。

## 数据存在哪

| 内容 | 位置 |
| --- | --- |
| 对话、楼层、角色卡索引 | Room 数据库（`databases/`） |
| 世界书、记录表、纪要、预设、插件、剧本、插图 | `files/` 下各自目录 |
| 模型地址、API Key、外观等设置 | SharedPreferences |

整库备份（设置 → 通用 → 备份全部数据）由用户主动导出成 zip，写到用户自己选的位置。
导出时 API Key 会被清空，恢复后需要重新填写。

## API Key 怎么存

模型与生图服务的 Key 用 AndroidKeyStore 生成的 AES/GCM 密钥加密后存
（`data/llm/ModelSettings.kt`），密文留在 SharedPreferences，明文不落盘、不进备份、
不写日志。导出的日志会过滤 `apiKey`、`Authorization` 和 `sk-` 开头的片段。

## 网络请求发往哪里

只有三类，且都由用户主动触发：

1. **模型与生图**：发往用户在「模型」「插图」设置里填写的地址（OpenAI 兼容 / Claude /
   Gemini / NovelAI / ComfyUI 等）。请求里带对话上下文与提示词，这是生成功能的必要内容。
2. **联网搜索插件**：开启后，构思和正文的搜索请求发往 DuckDuckGo 或 Bing，只发 GET，
   不访问内网地址（`data/web/Web.kt`）。
3. **卡片前端资源**：jQuery、zod、lodash、ejs 等已全部本地化进 `assets/`，卡页面 WebView
   不加载远程脚本。

没有统计、埋点、崩溃上报、推送或广告 SDK。崩溃与运行日志只写本机 `filesDir/crash/`，
只有在用户点「导出日志」时才作为文件给出。

## 明文 HTTP

`res/xml/network_security_config.xml` 允许 `http://`，目的是支持局域网或本机自建模型服务。
**填写 `http://` 地址时，该服务的请求与返回不加密**，同一局域网内可能被看到；
用公网服务时请填 `https://`。

## 卡内脚本

角色卡可以自带 JavaScript / EJS 模板和酒馆助手脚本，它们运行在受限的 WebView 与
`androidx.javascriptengine` 沙箱里，能读写本局的变量、记录表与部分界面能力
（权限清单见 `plugin/Plugin.kt`）。插件的网络访问受 manifest 里声明的域名限制。
**只导入你信任的卡**：卡内脚本能看到这一局对话的内容。

## 权限

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 访问用户填写的模型 / 生图地址，以及开启后的联网搜索 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` | 生成或改造进行中挂前台服务，切后台不被系统杀掉；任务结束即停 |
| `POST_NOTIFICATIONS` | 前台服务必须显示的通知，只在生成中显示 |

没有位置、通讯录、通讯记录、相机、麦克风、读写外部存储的权限。读写文件通过系统文件选择器
（SAF），由用户逐个授权。
