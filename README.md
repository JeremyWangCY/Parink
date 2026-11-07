# GoRP

Android 上的角色扮演客户端：读 SillyTavern 角色卡，接任意 OpenAI 兼容 / Claude / Gemini 服务生成楼层，几千楼的长对话要撑得住。Kotlin + Jetpack Compose，minSdk 26 / targetSdk 35。

## 跑起来

需要 JDK 17 与 Android SDK 35。

```bash
./gradlew.bat :app:assembleDebug                 # 出包：app/build/outputs/apk/debug/
./gradlew.bat :app:testDebugUnitTest             # JVM 单元测试
./gradlew.bat :app:assembleDebugAndroidTest      # 只编译 UI 冒烟测试 APK（CI 每次推送都跑）
./gradlew.bat :app:connectedDebugAndroidTest     # 连着真机 / 模拟器跑 UI 冒烟
```

要清掉上一次的单测结果用 `:app:cleanTestDebugUnitTest`，别手删 `app/build/test-results/`：留着旧 XML 会把「没跑」当「通过」。JVM 结果汇总看该目录下的 `TEST-*.xml`，UI 冒烟结果在 `app/build/outputs/androidTest-results/connected/`。UI 冒烟用 UiAutomator 读无障碍节点，不需要给 debug 包塞 `ui-test-manifest`。

## 代码结构

| 目录 | 内容 |
|---|---|
| `chat/` | 引擎层：`ChatEngine`（装配提示词、结算变量、楼层读写）、`TurnCache`、`Tags`（统一输出标签）、`Mvu`、`Swipes`、`Agent`、`ScriptLayer`、`TextDiff`、`FloorSearch` |
| `data/` | `db/`（Room：对话、楼层、记忆）、`card/`（卡解析与导出）、`llm/`（各家客户端与用量 `Meter`）、`memory/`（世界书、记录表、纪要）、`preset/`、`story/`、`image/`、`web/`、`Backup.kt` |
| `ui/` | Compose 界面：`chat/`（对话、阅读、弹层）、`cards/`（卡库）、`settings/`、`gallery/`、`theme/`（`Theme.kt` 配色、`Reading.kt` 排版） |
| `plugin/` | 插件沙箱（`androidx.javascriptengine`） |
| `template/` | 卡内模板变量的运行时 |

## 写代码前先认这几条

1. **不靠裁掉整段历史省资源**。几千楼的对话只在显示层分页（`ui/chat/ChatPaging.kt`）；发给模型的上下文由 `ChatEngine` 按 `CardSetups.window`（默认 4 轮）取窗口，再用 `Stages.PROMPT_CHARS`（48,000 字符）兜底防顶爆上下文，更早的楼由前情纪要、记录表和世界书补。别在 UI 层裁历史，也别把这个预算调低到掉文笔；改这两处前先读 `NOTES-components.md`。
2. **颜色只有一组**，全在 `ui/theme/Theme.kt` 的 `Hue`；界面代码不写 `Color(0x…)`。改动要过 `PaletteTest`（对比度低于 4.5 直接跑红）。槽位就七个：`page` / `raised` / `rule` / `faint` / `tint` / `good` / `warm`。
3. **字号行距走 `Reading`**，不写死 sp；中文不靠字重分层，粗体只给标题和按钮。
4. **正则里的花括号必须转义**（`\{`），Android 的 ICU 上未转义的花括号会在静态初始化时抛异常，整个 App 起不来。`RegexCompileTest` 拦这一类。
5. **密钥、真实卡、模板、预设、`z插图.json` 不进仓库**，`.gitignore` 已挡；测试只用合成数据。
6. **参考项目只参考思路，不搬代码**。ElecKoi（AGPL-3.0）只看设计，TauriTavern / dsh-tavern / st-chatu8 同理。

## 文档

- `NOTES-components.md` — 组件笔记：每个功能做什么、关键文件、怎么验证过、已知缺口。开头有按主题的索引。
- `NOTES-helper-scripts.md` — 酒馆助手脚本层：卡内 JS 跑在哪个 WebView 里、接口补齐到哪一步、实测结论与缺口。
