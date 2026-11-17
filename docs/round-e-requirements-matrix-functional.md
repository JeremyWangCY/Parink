# Round E 功能类要求核实矩阵（桌面端 GoRP）

- 审计范围：`core/src/**`、`desktop/src-tauri/src/**`、`desktop/src/**`；只读源码与日志，未改任何源码/配置/数据，未跑打包、未做 git 操作、未删文件。
- 参考：Android 原版 `C:\Users\Laptop\GoRP\app\...`（只读对照）；内置插件素材 `z插图.json`（16,100 字节，顶层 `entries`，仅 1 条 `entries."1"`，comment=`电影大师 V7.0 · NAI V5 轻小说插画导演（纯轻小说版）`）。
- 状态口径：FULL = 完整实现且行为可追；PARTIAL = 部分（缺哪块已写清）；MISSING = 找不到实现；UNVERIFIED = 有实现但静态无法证明（需真机/真实 Key）。仅有 UI 入口、无命令调用链的，最高 PARTIAL。
- 审计时间基准：2026-11-17（UTC+8）。

## 一、核实矩阵

| 条目编号 | 用户原话（摘 6–20 字） | 状态 | 桌面证据（file:line / 命令名 / 日志状态码） | 判断理由 | 最短补齐路径 |
|---|---|---|---|---|---|
| #10 | 分镜指令？不是按正文生成吗 | PARTIAL | `core/src/writing.rs:107-115` 内置 skill「挑镜头」(stage=`image`)；`desktop/src-tauri/src/illustrations.rs:253-263` 出图 scene 取正文前 1200 字；`illustrations.rs:269-273` full_prompt = scene + 卡名 + 风格 | 有「按正文挑瞬间」的方法 skill 并进入写作提示词（`commands.rs:1119`），但没有独立分镜/镜头规划产出物；图提示词是正文裁剪拼接，不跑镜头规划 agent | 若要分镜：在 image 阶段前加一次轻量镜头规划调用，输出景别/角色/构图再喂给出图；当前按正文直出已覆盖基本诉求 |
| #11/#12/#13/#14 | z插图 内置成适配 NAI V5 的提示词插件 | MISSING | 仓库内 grep `电影大师`/`每轮必出图`/`Character Prompt`/`Scene Composition`/`imgthink`：仅 `core/src/novel.rs:40` 命中 `imgthink`（标签解析名单，非提示词正文）；全仓无 `z插图.json`（json 清单见下「附注」）；`core/src/writing.rs:116-126` 仅有浓缩版内置 skill「NAI V5 提示词」（6 条要点，非原 entries 内容）；`illustrations.rs:269-273` 出图提示词未注入导演词；`docs/desktop-parity-plan.md:38` 自述「未做」，`:92`、`:136` 仍列待办 | z插图.json 的整套导演词条（imgthink 6 字段、payload 模板、角色标识规则、保底镜头等）未被移植为内置插件/世界书条目/插图阶段 skill；内置的同名方向 skill 只是摘要，且实际出图链路不消费它 | 把 `entries."1".content` 落为内置 image 阶段 skill 或内置世界书 constant 条目；在 `illustrate_message` 拼 prompt 时按后端版本套用；在插图设置里可查看/启用 |
| #11/#16/#17 | 纪要写在填表阶段，不要独立总结阶段；每 N 层更新 | FULL | `commands.rs:867` 注释「独立的自动纪要阶段已删除」；`run_due_fill` `commands.rs:868-972` 填表+周期纪要同一阶段；`commands.rs:899` `every = settings.summary_every()`；`:862` 周期表频率取 `every`；`:906` `due_sheet(...)` 过滤；`:945-971` `floor - last_to >= every` 才调 `summarize_range`；`core/src/cardsetup.rs:20` 默认 5，`:66` 字段，`:77-81` clamp 1–100；UI 可配：`desktop/src/types.ts:154`、`CardStudio.tsx:160`、`:300`「纪要周期（层）」 | 生成链里没有独立自动总结阶段；纪要随到期填表阶段写出，触发周期由 `summary_every` 控制且可在卡设置改 N 层。遗留：`SettingsCenter.tsx:658` 另有「自动纪要间隔 memory_every」输入，`features.rs:51` 仍在白名单，但后端已无消费方（grep `memory_every` 仅 3 命中），属孤儿设置项 | 删掉孤儿 `memory_every` UI/白名单（或接回现有周期逻辑）；其余无需补 |
| #30 | 插图默认展开；图下四操作：重生成/下载/看参数/删除(二次确认) | PARTIAL | 组件 `ChatView.tsx:69-135` `IllustrationStrip`；默认渲染：`:111-117` 有记录即出图，`:79` `params=false`；重新生成：`:122` → `App.tsx:264` `api.generateIllustration` → `illustrations.rs:220` `generate_illustration`；下载：`:123` → `:99-105` 前端 anchor `download`（后端无落盘命令，tauri src grep `download`/`save_file` 0 命中）；查看参数：`:124` 切换，`:128-133` 展示 prompt/negative/model/seed/楼层/槽位；删除：`:107` `window.confirm` 二次确认 → `App.tsx:273` `api.deleteIllustration` → `illustrations.rs:150` `delete_illustration`；API 封装 `api.ts:32-36` | 四操作入口与后端调用链基本齐全，删除有二次确认，图片块默认内联展开。缺/存疑：① 下载纯前端 base64 anchor，WebView2 下是否触发原生保存对话框无法静态证明，且无后端保存命令；② 参数面板的负面词/种子常为空——记录落库时 `illustrations.rs:311` `negative` 置空、`:316` `seed` 为 `None`；③ 参数面板默认收起（用户原话「默认展开」若指参数面板则未满足） | 补一个后端「保存插图到磁盘」命令（走保存对话框）；出图时回填 negative/seed；确认参数面板默认展开口径 |
| #31 | 左右滑可看之前生成的图 | PARTIAL | 同楼多版本：`ChatView.tsx:75` 按 `createdAt` 排序，`:82-84` 定位 selected，`:93-98` `move()` 切换并 `onSelect`；前后箭头 `:113` 上一张 / `:117` 下一张（`ordered.length > 1` 才出现）；后端 `illustrations.rs:195-217` `select_illustration`，`:292-297` 按 `slot_id` 归组；grep 插图区 `touch`/`swipe`/`pointer`/`TouchStart` 无手势命中（`swipe` 命中均为正文版本切换，与插图无关） | 多版本前后切换链路存在（箭头按钮 + 选中态持久化）；但没有触摸/指针左右滑动手势，原话「左右滑」的手势交互未实现 | 在插图 main 容器上加 pointer/touch 滑动判定（阈值切上一张/下一张），复用现有 `move()` |
| #22–#29（自测手段 / 镜像 base_url） | NAI 与镜像 API 自己测，别老让用户测；镜像可自定义地址 | PARTIAL | 文本模型自测：`commands.rs:61-80` `test_profile`（真实 16-token 补全），`main.rs:105` 注册，`SettingsCenter.tsx:355`「测试连接」按钮，`api.ts:15`；模型列表探测：`commands.rs:83-109` `list_profile_models`，`SettingsCenter.tsx:295-298`；单测：core 86 个 `#[test]/#[tokio::test]`，`llm.rs:1138` 本地 mock server 集成测试；前端 4 个 `*.test.ts`；静态核查脚本 `.verify/check.ps1`。base_url 覆盖：LLM `llm.rs:83-92` OpenAI 兼容 endpoint 覆盖、`:796-819` `list_models`；出图 `imagegen.rs:23` `normalize_endpoint`、`:203-216` `is_official_nai`、`:219-220` `nai_candidate_urls`、`:373-386` 镜像候选 URL 测试；前端地址可填：`SettingsCenter.tsx:294`（LLM）、`:312`（图片）、`:320`（语音） | 自测框架存在（连接测试按钮 + 单测 + 探活脚本），自定义 base url 代码与 UI 都支持；但图片服务没有独立「测试连接」入口（`IllustrationPanel` `:431-458` 无测试按钮），自测不闭环到出图链路 | 给图片/语音服务加同款 `test_profile` 式探测命令；把镜像端点纳入可重复探活脚本 |
| #22–#29（真实链路证据） | 真实 Key / 镜像跑通的实测证据 | UNVERIFIED | 探活日志 `.verify/endpoint-probe.log`（`RUN_AT=2026-11-17T00:42:04+08:00`，无鉴权/假 Key）：`openai-tts GET -> HTTP 401`；`gemini-tts GET -> HTTP 404`；`minimax-tts GET -> HTTP 404`；`novelai-image GET -> HTTP 405 Method Not Allowed`。日志无镜像（OpenAI 兼容第三方 base_url）条目；仓库内无真实 Key 往返记录 | 401/404/405 只能证明网络层可达/方法不允许，不等于出图或对话链路跑通；真实 Key 下的 NAI 出图、镜像对话往返在静态材料中无证据，需带 Key 实测 | 用真实 Key 跑一次 `test_profile` 与一次出图，把状态码/返回摘要记入 `.verify/`；补一个镜像 base_url 的探活条目 |
| #47 | 导出设置/文本/插图/API 配置，可勾选选择内容 | MISSING | 现有导出：全量备份 `SettingsCenter.tsx:673-677` `exportBackup`、`:703` 按钮；后端 `core/src/backup.rs:52-96` `export_backup` 全量快照（无类别/选择参数）；单聊 JSONL `ChatView.tsx:299`、EPUB `:300`、单卡 `CardStudio.tsx:282`。按模型选择的 API 分包：`api_transfer.rs:55` `export_api_bundle(profile_ids, password)`、`api.ts:26-27`、`main.rs:175` 注册，但前端无调用点（grep `exportApiBundle` 仅 `api.ts` 一处定义）；前端 grep `SelectionTree`/`anySelected` 0 命中；无 `ExportDialog` 组件（组件清单无此文件） | 桌面端是「全量 zip 一把梭」，没有设置/文本/插图/API 分类勾选树；按模型勾选的 API 分包后端已写好但未接 UI，更没有跨类别勾选导出 | 复用 `export_api_bundle` 的选择语义，在关于页加分类勾选对话框（设置/对话文本/插图/API 配置/Key），后端 `export_backup` 增选项目过滤；参考 Android `TransferSheets.kt` 的 SelectionTree |
| #53 | 公开前清理仓库（只报告，未删） | PARTIAL | 见下「二、仓库清理清单」；`.gitignore` 覆盖 `target/`（`:53`）、`desktop/dist/`（`:55`）、`build/`（`:3`）、`/*.png`（`:45`）、`/*.json`（`:46`）；未覆盖项见清单。调试代码：`desktop/src` grep `remote-debugging`/`additionalBrowserArgs`/`9222`/`console.log` 0 命中；tauri src 15 处 `eprintln!` 为常规 stderr 错误日志（`commands.rs:880/890/932/960/1049/1072/1237/1281/1381/1995/2038` 等），非遗留调试断点 | 仓库仍有大量评审产物、构建中间目录、临时脚本、密钥转储工具与未忽略日志待清理；源码内未发现浏览器调试端口/临时调试参数残留 | 见清单逐项处理；公开前至少把未忽略的产物目录与日志加入 `.gitignore` 或移出仓库 |

## 二、仓库清理清单（#53，只读盘点，未执行删除）

### 2.1 未被 `.gitignore` 覆盖、公开前应处理的内容

| 类别 | 路径/文件 | 说明 |
|---|---|---|
| 评审产物目录 | `.verify/` | `adopted/GoRP_round-e_0.955_setup.exe`（约 3.8 MB 安装包）、`judge-round-b/c/d/e.json`、`supervisor-round.json`、`round-e-gui-record.md`、`endpoint-probe.log`、`check.ps1`、`run-round-e-pipeline.ps1`；`gui-test/` 含 `driver/msedgedriver.exe` + `edgedriver.zip`、30 张 `shots/*.png`、`db_probe1..10.py` 等临时探针脚本与 driver 日志；`backup-artifacts/styles.css.before-hand` 备份样式 |
| 构建中间目录 | `target-check/`、`target-msvc-check/` | 带 `.rustc_info.json`/`CACHEDIR.TAG`/`debug/`；`.gitignore:53` 只挡了 `target/`，这两个未挡（`target/`、`desktop/dist/` 已忽略且磁盘上存在） |
| 历史/会话转储 | `.history/` | `session.zip` + `unzip/session.v4.jsonl` + `subagents/` 两个子会话 jsonl，属本地会话历史 |
| 密钥转储工具 | `.keycheck/`（`KeyCheck.java`/`.class`）、`.keydump/`（`keydump.jar`、`dex/classes.dex`、`classes/helper/KeyDump.class`、`helper/KeyDump.java`） | 用于解密/导出 Key 的辅助工具，源码内未见硬编码 Key，但公开仓库不应携带；均未被 ignore |
| 根目录日志 | 根目录 82 个 `*.log`（`.build-*.log`、`.check-*.log`、`.test-*.log`、`.tsc-*.log`、`.unittest-*.log`、`.clippy.log`、`.gradle-compile.log`、`.pip-pillow.log` 等） | `.gitignore:20-21` 只挡 `hs_err_pid*`/`replay_pid*`，其余未挡 |
| 根目录临时脚本 | `.ejs-check.js`、`.icon.py`、`.migrate-android.py` | 一次性迁移/检查脚本，未被 ignore |
| 备份图标目录 | `desktop/src-tauri/icons-before-gorp/`、`icons-before-notebook/` | 改图标前的旧素材备份目录 |
| 孤儿设置项 | `SettingsCenter.tsx:658` `memory_every` 输入 + `features.rs:51` 白名单 | 后端已无消费方（旧独立总结阶段残留），建议随 #16/#17 一并清掉 |

### 2.2 已被忽略 / 无需处理

- `target/`、`desktop/dist/`、`app/build/`、`.gradle/`、`.kotlin/`、`node_modules/` 已在 `.gitignore`。
- 根目录 17 个 `*.png` 被 `/*.png` 覆盖；根目录 `*.json` 被 `/*.json` 覆盖。
- 源码内未发现 `additionalBrowserArgs`、`remote-debugging-port`、`--inspect`、`9222`、前端 `console.log` 残留。

## 三、计数

- FULL：1 条（#11/#16/#17 纪要阶段与周期）
- PARTIAL：5 条（#10 分镜、#30 插图四操作、#31 版本浏览手势、#22–29 自测手段/base_url、#53 仓库清理）
- MISSING：2 条（#11–14 z插图 NAI V5 插件内置、#47 分类勾选导出）
- UNVERIFIED：1 条（#22–29 真实 Key / 镜像往返实测）

**直白结论**：生成链的阶段重构（纪要并入填表、按 N 层触发）已落地可追；插图交互与自测框架有骨架但多处半成品；z插图导演词内置、分类勾选导出两块基本缺失；真实 NAI/镜像链路尚无带 Key 的实测证据；仓库公开前需先清理 `.verify/`、`target-check*`、`.history/`、`.keycheck/.keydump/`、根目录日志与临时脚本，并补全对应 `.gitignore`。

## 附注：搜索关键词无命中记录

- 仓库内未找到 `z插图.json` 文件本体；`z插图` 字样仅命中 `README.md:44`、`docs/desktop-parity-plan.md:38/92/136`（均说明未内置/不进仓库）。
- `exportApiBundle` 前端调用点：仅 `desktop/src/lib/api.ts:26-27` 定义，无 tsx 调用。
- 插图区触摸滑动手势：`touch`/`swipe`/`pointer`/`TouchStart`/`TouchEnd` 在插图组件无命中。
- 后端插图下载落盘命令：`download`/`save_file`/`saveFile`/`保存图片` 在 `desktop/src-tauri/src` 0 命中。
