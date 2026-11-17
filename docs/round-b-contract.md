# Round B · 跨模块接口契约（编排者冻结，worker 不得擅自改动）

本文件是 Round B 五路并行修改的唯一接口事实来源。任何模块若需要改签名，先按本文件实现，不要在实现期自行改名；确需变更请在交付说明里列出并说明理由。

基线提交：`a3213c4`（Round A 已采纳版本，安装包时间 2026-11-16 22:15）。

## 0. 文件所有权（严禁越界写别人的文件）

| 归属 | 文件 |
| --- | --- |
| 编排者（已冻结，勿改） | `core/src/cardsetup.rs`、`core/src/usage.rs`、`core/src/lib.rs`、`desktop/src/lib/api.ts`、`desktop/src/types.ts`、`desktop/src-tauri/src/main.rs` |
| W1 core 生成内核 | `core/src/llm.rs`、`core/src/model.rs`、`core/src/prompt.rs`、`core/src/preset.rs`（可向 `core/src/usage.rs` 追加 helper，不得改已有结构） |
| W2 生成编排与工具 | `desktop/src-tauri/src/commands.rs`、`desktop/src-tauri/src/plugin.rs`、`desktop/src-tauri/src/extras.rs`、`desktop/src-tauri/src/illustrations.rs`、新建 `desktop/src-tauri/src/agent.rs`、新建 `desktop/src-tauri/src/webtools.rs` |
| W3 数据面与设置 | `core/src/store.rs`、`core/src/card.rs`、`core/src/sheets.rs`、`core/src/memory.rs`、`core/src/backup.rs`、`desktop/src-tauri/src/features.rs` |
| W4a 对话渲染 | `desktop/src/components/MessageContent.tsx`、`desktop/src/components/ChatView.tsx`、`desktop/src/components/Inspector.tsx`、`desktop/src/App.tsx`、`desktop/src/styles.css`、新建 `desktop/src/lib/tags.ts` |
| W4b 卡与设置界面 | `desktop/src/components/Sidebar.tsx`、`desktop/src/components/CardStudio.tsx`、`desktop/src/components/SettingsCenter.tsx`、`desktop/src/components/StoryPanel.tsx` |

`main.rs` 的命令注册由编排者在合并期统一添加：worker 只需在交付说明里写清「新增命令 fn 全名 + 参数名」，不要改 `main.rs`。
`api.ts` / `types.ts` 的前端包装已由编排者预先写好，前端 worker 直接用，不要改。

## 1. core 侧接口（W1 负责实现）

### 1.1 PromptMessage 扩展（`core/src/model.rs`）

```rust
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct PromptMessage {
    pub role: String,
    pub content: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tool_calls: Option<Vec<ToolCall>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tool_call_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
}
```

必须提供构造器，避免全仓结构体字面量改造失控：

```rust
impl PromptMessage {
    pub fn user(content: impl Into<String>) -> Self;
    pub fn system(content: impl Into<String>) -> Self;
    pub fn assistant(content: impl Into<String>) -> Self;
    pub fn assistant_calls(content: impl Into<String>, calls: Vec<ToolCall>) -> Self;
    pub fn tool_result(call_id: impl Into<String>, name: impl Into<String>, content: impl Into<String>) -> Self;
}
```

### 1.2 工具与响应结构

```rust
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ToolSpec {
    pub name: String,
    pub description: String,
    /// JSON Schema 对象；协议层按各自形状转换。
    pub parameters: serde_json::Value,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ToolCall {
    pub id: String,
    pub name: String,
    /// 已解析的 JSON 对象；模型给的非法串要保留原文到 `raw`，不得丢弃。
    pub arguments: serde_json::Value,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub raw: String,
}

pub struct StreamOutcome {
    pub text: String,
    pub calls: Vec<ToolCall>,
    pub usage: crate::usage::Usage,
    pub finish_reason: String,
}
```

### 1.3 生成入口

```rust
// 新增：带工具的多协议单轮流式请求（OPENAI / CLAUDE / GEMINI 三协议都要带 tools 并解析 tool_calls）
pub async fn stream_with_tools<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[ToolSpec],
    cancel: CancellationToken,
    on_delta: F,
) -> Result<StreamOutcome>
where F: FnMut(&str);

// 保留旧签名（内部转调 stream_with_tools，tools 传空），全仓现有调用点不得被迫改造
pub async fn stream_model<F>(config, messages, cancel, on_delta) -> Result<String>;
```

要点：三协议必须解析流式 usage（OpenAI `usage` 尾包与 `stream_options.include_usage`、Claude `message_start.usage` + `message_delta.usage`、Gemini `usageMetadata`）；`tools.is_empty()` 时不得在请求体里出现 `tools`/`tool_choice` 字段。

### 1.4 历史裁剪（`core/src/prompt.rs`）

```rust
pub const DEFAULT_CHAR_BUDGET: usize = 48_000; // 对齐 Kotlin Stages.fitBudget

/// 先按窗口取最近 N 楼（window 单位为层，一层=user+assistant），再按字符预算从最早处裁掉整层。
pub fn trim_history(history: &[Message], window: u32, char_budget: usize) -> Vec<Message>;
```

`trim_history` 必须保证：不从中间截断某一层；首楼 system/开场白不被预算裁掉时保持顺序；空内容楼层被跳过（与 `build_prompt` 现有过滤一致）。

### 1.5 预算接入 `core/src/preset.rs`

`build_prompt` / preset 组装完成后，对 messages 再执行一次按 `DEFAULT_CHAR_BUDGET` 的整层裁剪（保留 system 与最后两轮），并把结果长度记入日志用的 `trimmed_chars`。函数名与签名：

```rust
pub fn fit_budget(messages: Vec<PromptMessage>, char_budget: usize) -> (Vec<PromptMessage>, usize);
// 返回 (裁剪后消息, 被裁掉的字符数)
```

## 2. Store 侧接口（W3 必须第一批实现，W2 直接调用）

```rust
impl Store {
    pub fn card_settings(&self, card_id: &str) -> crate::Result<crate::CardSettings>;
    pub fn save_card_settings(&self, card_id: &str, settings: &crate::CardSettings)
        -> crate::Result<crate::model::CardSummary>;

    /// 建表 `usage_log(id, at, chatId, stage, model, inputTokens, cachedTokens, outputTokens, millis, firstTokenMillis, toolCalls)`
    pub fn record_usage(&self, record: &crate::UsageRecord) -> crate::Result<()>;
    pub fn usage_summary(&self, chat_id: Option<&str>, limit: u32) -> crate::Result<crate::UsageSummary>;
}
```

`usage_log` 建表语句加在 `store.rs` 的 `SCHEMA` 里（`Store::open` 已有 `execute_batch(SCHEMA)`，老库自动补表）。

## 3. Tauri 命令面（新增 7 个，签名冻结）

| 命令 | 参数 | 返回 | 实现方 |
| --- | --- | --- | --- |
| `card_settings_get` | `cardId: String` | `CardSettings` | W3（features.rs） |
| `card_settings_save` | `cardId: String`, `settings: CardSettings` | `CardSummary` | W3（features.rs） |
| `usage_stats` | `chatId: Option<String>` | `UsageSummary` | W3（features.rs） |
| `plugin_set_enabled` | `name: String`, `enabled: bool` | `DocumentSummary` | W2（plugin.rs） |
| `list_all_illustrations` | 无 | `Vec<GalleryGroup>` | W2（illustrations.rs） |
| `plan_turn` | 已有（`chatId`,`profileId`,`input`）→ 前端接上 | `String` | W2（extras.rs，不改签名） |
| `update_tables` | 已有（`chatId`,`profileId`,`messageId?`）→ 前端接上 | `Value` | W2（extras.rs，不改签名） |

`GalleryGroup` 形状（serde camelCase）：

```rust
pub struct GalleryGroup {
    pub chat_id: String,
    pub chat_title: String,
    pub card_name: String,
    pub illustrations: Vec<crate::model::Illustration>,
}
```

前端已预置的包装（`desktop/src/lib/api.ts`）：
`cardSettingsGet` / `cardSettingsSave` / `usageStats` / `pluginSetEnabled` / `listAllIllustrations` / `planTurn` / `updateTables`。

## 4. 生成链路目标顺序（W2 落地，W1/W3 提供能力）

1. 取卡级设置 → `window`、`person`、`words`、`checks`、`stageModels`、`summaryEvery`、`autoIllustrate`；
2. `trim_history(all_messages, window, DEFAULT_CHAR_BUDGET)`；
3. 阶段模型解析：`stageModel("plan"|"write"|"update"|"review")` 命中则用该 profile，否则用当前 `profileId`；
4. 构思阶段：`plan_turn` 逻辑进自动链路（产出 `<recall>`/plan 文本进 note），失败不阻断正文；
5. 正文阶段：`build_prompt` → `stream_with_tools`（工具集 = 内置 `web_search`/`fetch_url`（受 `plugin_search` 开关）+ `roll_dice`（受 `plugin_dice` 开关）+ 插件 manifest tools），最多 6 轮工具往返；
6. 评审阶段（`auto_review` 保留）；
7. 落楼 → 变量结算 → 到期填表（含纪要表，按 `summaryEvery` 层周期，**删除独立 summarize 阶段**）→ 插件 `reply` → 可选自动配图（`autoIllustrate`）；
8. 每阶段写一条 `usage_log`（stage 取 `plan|write|review|update|image`），工具往返计入 `toolCalls`。

## 5. 开关语义（禁止死开关）

| 设置键 | 必须真实生效的路径 |
| --- | --- |
| `plugin_search` | `web_search`/`fetch_url` 是否进入工具循环 |
| `plugin_dice` | `roll_dice` 工具是否进入工具循环；关则骰子面板仍可用但模型不可自掷 |
| `plugin_sheets` | 到期填表阶段是否执行 |
| `plugin_script` | 已有（剧本片段注入） |
| `illustration_enabled` | 自动配图阶段是否执行 |

## 6. 前端标签语义（W4a 落地）

`desktop/src/lib/tags.ts` 必须导出：

```ts
export type ReplyTags = {
  content: string;            // <content> 正文（缺标签则整段）
  options: string[];          // <options> 内每行/每个 <option>
  status: string | null;      // <status>
  recap: string | null;       // <recap>
  think: string | null;       // <think>
  plan: string | null;        // <plan>（构思）
};
export function parseReplyTags(raw: string): ReplyTags;
```

规则：标签可嵌套/重复，取首个闭合块；未闭合标签按纯文本留在 content；`<content>` 存在时 content 只取块内文本，其余块外的散字并回 content 末尾；选项行支持 `1.` `-` `*` 前缀与 `<option>` 子标签。

## 7. 验证与证据（所有 worker 共同遵守）

- 只用 debug 检查，不要跑 release 打包：`cargo check`（在工作区根或 `desktop/src-tauri`）。
- 环境变量固定：`RUSTUP_TOOLCHAIN=1.91.0-x86_64-pc-windows-msvc`、`RUSTC=C:\Users\Laptop\.rustup\toolchains\1.91.0-x86_64-pc-windows-msvc\bin\rustc-bigstack.exe`、`CARGO_BUILD_JOBS=1`。release 打包参数由编排者在统一验证阶段使用。
- 前端只跑 `npx tsc --noEmit`（在 `desktop` 下）。
- 不得读写 `%APPDATA%\dev.gorp.desktop\gorp.db`，不得删除任何 `dev.gorp.desktop.backup-*` 或 `gorp.db.before-ui-test`。
- 交付必须包含：改了哪些文件（绝对路径）、每条验收条件的取证命令与真实输出片段、以及仍未解决的问题。
