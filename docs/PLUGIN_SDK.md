# Parink 插件开发指南（SDK v2）

Parink 插件是**单个 `.js` 文件**，无需构建工具、无需安装依赖，桌面端（当前仅 Windows 发布）与移动端（Android，Beta）**同一份代码通用**。插件 API 与平台无关，但宿主实现目前只覆盖上述平台——macOS / Linux 还在 roadmap，尚无构建产物。用户可以通过「设置 → 插件 → 导入插件」从本地 `.js` 文件或 HTTPS 链接一键安装。

---

## 1. 清单头（Manifest）

每个插件文件开头必须包含 `/*@parink { ... } */`（向下兼容 `/*@gorp { ... } */`）JSON 清单：

```js
/*@parink {
  "id": "my-plugin",
  "name": "我的插件",
  "version": "1.0.0",
  "description": "一句话说明插件用途",
  "permissions": ["prompt", "chat", "storage", "ui", "commands"],
  "hooks": ["prompt", "reply", "panel", "beforeSend", "afterGenerate", "onChatOpen"],
  "hosts": ["api.example.com"],
  "commands": [
    { "name": "hello", "description": "打个招呼", "usage": "/hello [名字]" }
  ],
  "tools": [
    {
      "name": "lookup_lore",
      "description": "查询外部资料",
      "parameters": {
        "type": "object",
        "properties": { "q": { "type": "string" } },
        "required": ["q"]
      }
    }
  ],
  "config": [
    { "key": "prefix", "label": "前缀", "type": "text", "default": "【系统】" }
  ]
} */
```

---

## 2. 权限清单（`permissions`）

按需声明，安装时向用户透明展示：

| 权限 | 说明 |
| --- | --- |
| `prompt` | 允许通过 `prompt` 钩子向模型注入提示词备注 |
| `ui` | 允许提供交互面板（`panel` 钩子） |
| `tools` | 允许向 Agent 注册自定义 function calling 工具 |
| `commands` | 允许注册 `/斜杠命令` |
| `chat` | 允许读取对话信息、历史消息（最多 200 条）、关键词搜索、当前人设 |
| `chat:write` | 允许编辑历史消息或向对话追加消息 |
| `card` | 允许读取当前角色卡字段、卡级设置与当前玩家人设 |
| `worldbook` | 允许列出、检索、读取、创建/更新绑定世界书条目 |
| `sheets` | 允许读取当前记忆表格定义与数据，以及写入表行 |
| `variables` | 允许读写当前楼层的 MVU 变量 |
| `story` | 允许读写剧情线程、伏笔线索与可选行动 |
| `dice` | 允许调用内置骰子与检定引擎（`roll` / `check`） |
| `storage` | 允许使用全局 `parink.storage` 与按对话隔离的 `parink.chatStorage` |
| `net` | 允许调用 `parink.fetch`（须在 `hosts` 声明允许域名，或写 `"*"`） |
| `model` | 允许调用 `parink.ask` 与 `parink.models.list` |
| `send` | 允许通过 `parink.input()` 填字或 `parink.send()` 自动发言 |

---

## 3. 生命周期钩子（`hooks`）

所有钩子均支持 `async / await`，全局对象是 `parink`；旧插件文件里的 `gorp` 是保留的等价别名：

- **`parink.on('prompt', async (ctx) => string | { notes })`**
  正文生成前执行，返回的文本作为插件备注注入提示词。
- **`parink.on('beforeSend', async ({ chatId, text }) => string | { text?, cancel?, reply? })`**
  玩家发送消息前拦截：可改写用户输入，或返回 `{ cancel: true, reply: '提示文字' }` 阻止发送。
- **`parink.on('afterGenerate', async ({ chatId, text }) => string | { text })`**
  模型生成完毕、落楼入库前执行：可对正文做正则清洗、格式转换、状态栏剥离等后处理。
- **`parink.on('reply', async ({ chatId, message }) => void)`**
  落楼后异步触发，适合推进外部剧本、更新养成数值、同步第三方服务。
- **`parink.on('onChatOpen', async ({ chatId }) => void)`**
  用户切换/打开对话时触发。
- **`parink.on('onFloorRollback', async ({ chatId, keepThroughSeq }) => void)`**
  用户回滚楼层时触发。
- **`parink.on('panel', async ({ action, values, chatId }) => PanelNode[])`**
  打开或点击插件面板按钮时触发，返回声明式 UI 节点数组。
- **`parink.command('name', async (args, ctx) => string | void)`**
  处理用户在聊天框输入的 `/name args` 命令。
- **`parink.tool('name', async (args, ctx) => string | object)`**
  供 AI Agent 在工具循环中自主调用。

---

## 4. 完整宿主 API（`parink.*`）

完整 TypeScript 类型定义见 [`docs/parink-plugin.d.ts`](./parink-plugin.d.ts)：

- **存储**：`parink.storage`（全局自动持久化）、`parink.chatStorage.get/set/replace`（按对话独立存档）、`parink.config`（用户配置）
- **对话**：`parink.chat.info()`、`parink.chat.messages({ limit, offset, role })`、`parink.chat.search(query)`、`parink.chat.editMessage(id, content)`、`parink.chat.appendMessage(role, content)`
- **角色与人设**：`parink.card.get()`、`parink.persona.get()`
- **世界书**：`parink.worldbook.list()`、`parink.worldbook.search(query)`、`parink.worldbook.get(uid)`、`parink.worldbook.upsert(entry, { book })`
- **记忆表格**：`parink.sheets.list()`、`parink.sheets.read(table?)`、`parink.sheets.write(table, rows)`
- **楼层变量**：`parink.variables.get(path?)`、`parink.variables.set(path, value)`
- **剧情工具**：`parink.story.get()`、`parink.story.save({ threads, clues, options })`
- **骰子引擎**：`parink.dice.roll('2d6+3')`、`parink.dice.check('1d20+5', 15, 'advantage')`
- **网络与模型**：`parink.fetch(url, init)`、`parink.ask(prompt, { system, profileId, temperature, maxTokens })`、`parink.models.list()`
- **交互副作用**：`parink.toast(msg)`、`parink.input(text)`、`parink.send(text)`、`parink.log(...args)`

---

## 5. 面板 UI 节点（`PanelNode`）

`panel` 钩子可返回以下 15 种原生组件（自动适配明暗主题与手机端）：

`text`、`button`、`input`、`toggle`、`select`、`badge`、`progress`、`slider`、`number`、`image`、`card`、`list`、`row`、`column`、`divider`。

---

## 6. 示例插件

仓库 `docs/examples/plugins/` 提供 3 个可直接导入使用的完整示例：
1. [`script-engine-example.js`](./examples/plugins/script-engine-example.js) — 第三方外置剧本引擎（`chatStorage` + `prompt` + `reply` + `panel` + `/script` 命令）
2. [`rpg-status-hud.js`](./examples/plugins/rpg-status-hud.js) — RPG 状态与检定面板（`variables` + `sheets` + `dice` + `card/progress/badge` 富组件）
3. [`text-polisher.js`](./examples/plugins/text-polisher.js) — 输入/输出后处理与自定义斜杠命令（`beforeSend` + `afterGenerate` + `/note`）
