# 插图大修（claude/image-overhaul）

起点：origin/claude/merge-all-3（4eb6426）。对照 st-chatu8 本地 3.1.8 和上游 3.2.1（`git fetch` 到 `gorp-refs/st-chatu8`，没有检出、没有运行里面的任何东西）。
**只学思路和参数结构**：st-chatu8 是 AFPL 授权、作者声明禁止抄袭，这里没有复制它的代码、预设和提示词。NovelAI 的模型 id、采样器名、噪点表名是 NovelAI 接口本身的取值，不是 st-chatu8 的内容。

## 一、审计：现有代码的问题

把现有插图代码当作不可信，从头读了一遍。按严重程度排。

### 逻辑错误

| # | 位置 | 问题 | 后果 | 处理 |
|---|---|---|---|---|
| 1 | `ImagePlugin.reroll` | 新种子用 `UUID.mostSignificantBits`，可能是负数或超过 2³² | NovelAI 只收 0~4294967295，重新抽卡直接 400；SD 把负数当随机 | 第 1 批修：种子统一走 `ImageFormats.seed()`，范围 0~2³²-1 |
| 2 | `Illustrations.write` / `list` | 索引直接 `writeText`，读失败时 `getOrDefault(emptyList())` | 写到一半崩溃（或磁盘满）→ 索引损坏 → 下一次写入把这一局所有插图记录清空 | 第 1 批修：先写临时文件再改名；读坏了不再当成空表覆盖 |
| 3 | `Illustrations` 全部写方法 | 读-改-写没有锁 | 插图 agent 一楼画两张、玩家同时点重试时，后写的覆盖先写的，占位一直转圈或图丢失 | 第 1 批修：按对话加锁 |
| 4 | `ImageClient.comfy` | 轮询用 `Thread.sleep`，不看协程是否取消；不读 `/history` 里的报错 | 点「停止」停不下来；工作流节点报错时干等 5 分钟才超时 | 第 3 批修（ComfyUI 一起做） |
| 5 | `ImageFormats.workflow` | 先换 %prompt% 再换 %negative%，提示词里本身含 `%negative%` 等字样会被二次替换 | 极少见，但会把负面词塞进正向 | 第 3 批修 |
| 6 | `ImageFormats.novelAiBody` | `cfg_rescale` 写死 0、`noise_schedule` 写死 karras；V5 的噪点表也不能选 | 玩家没法照官网调参 | 第 1 批修：都进设置 |
| 7 | `ImageFormats.naiQuality` | `nai-diffusion-furry-3` 不含 `diffusion-3`，落到 V4.5 的质量词 | Furry V3 质量词不对 | 第 1 批修：按模型代际判断 |
| 8 | `ImageClient.novelAi` | 尺寸只按 64 向下取整，不管像素上限 | 自定义大尺寸时扣 Anlas 或被拒，玩家不知道为什么 | 第 1 批修：尺寸档按官网档位给，自定义时提示超出免费档 |

### 设计问题

| # | 问题 | 处理 |
|---|---|---|
| A | 设置分散在两处：出图参数在「服务 → 模型」里，画风在「插图」页；插图页顶上只显示当前模型，不能选 | 第 1 批：插图页第一行选生图工具，下面跟着工具变 |
| B | 画风编辑器顶上「SD 标签 / NovelAI / 自然语言」三选一，玩家要自己知道该改哪套 | 第 1 批：去掉分段，按当前工具的写法编辑和显示 |
| C | 画风模板里的 `{{setting}} {{lighting}} {{camera}}` 占位从来不会被填，出图时直接删掉 | 第 1 批：模板编辑只提示真的会被替换的占位 |
| D | 采样器是自由文本框，NovelAI 有固定几个取值也让玩家手打 | 第 1 批：NAI 采样器、噪点表、模型改成选项 |
| E | 出图参数存成 SharedPreferences 里的平铺字段，每加一个参数就要改读写两处 | 第 1 批：`ImageTuning` 整个序列化成一个 `tuning` 对象，旧的平铺字段仍能读 |
| F | 图片一律存成 `.png`，实际可能是 JPEG / WebP | 不影响显示，暂不改（改名牵扯备份和图库） |

## 二、对照 st-chatu8 的功能清单

状态：✅ 已有 · 🔨 这次做（标批次） · ⏳ 后续 · ✖ 不做

| 功能 | st-chatu8 | GoRP 状态 |
|---|---|---|
| 生图工具选择放最上面 | 每个后端一页 | 🔨 第 1 批：插图页第一行 |
| NAI 模型（V3 / Furry V3 / V4 / V4.5 / V5） | 有 | 🔨 第 1 批：选项 + 自填 |
| NAI 采样器 / 步数 / scale / cfg rescale / 噪点表 | 有 | 🔨 第 1 批 |
| NAI 负面预设（重 / 轻 / 人物 / 无） | 有（另有 Furry 专用） | ✅ 保留四档 |
| NAI 质量词 | 有 | ✅ 改成按代际 |
| NAI 分角色 + 中心点 | 有 | ✅；🔨 第 1 批加开关（关了就拼成一句） |
| NAI 尺寸档 | 有 | 🔨 第 1 批：竖 / 横 / 方 / 小图 / 壁纸档 |
| NAI 出图间隔、Anlas 查询 | 有 | ✅ 搬到插图页 |
| NAI SMEA / DYN / Variety / Decrisp | 有 | ✖ V4 以后作用有限 |
| NAI V5 effort、透明背景 | 有 | ⏳ 等 V5 接口稳定 |
| NAI vibe transfer / 角色参考 / 导演参考 | 有 | ✅ 第 2 批数据和请求层；设置界面待截图反馈后收尾 |
| 图生图 / 局部重绘 | 有 | ✅ 第 2 批请求层（NAI、SD WebUI、OpenAI、Gemini 图生图；NAI、SD、gpt-image / DALL·E 2 局部重绘）；入口界面待收尾 |
| SD WebUI 采样器 / 步数 / CFG | 有 | ✅ |
| SD hires fix / ADetailer / clip skip / VAE / 调度器 | 有 | 🔨 第 3 批 |
| SD LoRA 列表、身份验证 | 有 | 🔨 第 3 批 |
| ComfyUI 工作流预设与编辑、占位符、LoRA 链 | 有 | ✅ 占位符和 LoRA 链；🔨 第 3 批：工作流预设、报错与取消 |
| OpenAI 尺寸 / 质量 / 风格 | 有 | 🔨 第 1 批：质量进设置 |
| Gemini 宽高比 / 图片大小 | 有 | ✅ 宽高比；🔨 第 1 批：图片大小 |
| 固定正 / 负提示词、画风预设 | 有 | ✅ 画风模板；🔨 第 1 批按工具显示 |
| 提示词替换规则 | 有 | 🔨 第 4 批 |
| 标签库 / 补全、翻译、tag 编辑页 | 有 | 🔨 第 4 批 |
| 任务管理（队列、进度、取消） | 有 | 🔨 第 4 批 |
| 流式输出时预先出图 | 有 | 🔨 第 4 批 |
| token 统计 | 有 | 🔨 第 4 批 |
| Imagen、runninghub、grok 等后端 | 有 | 🔨 第 4 批（先 Imagen） |
| 视频生成 | 有 | ✖ 用户明确不要 |
| 查看器双指缩放 | 有 | ⏳ 等查看器 inset 分支合入后再做 |

## 三、批次

- **第 1 批**：设置页重构 + NAI 完整参数 + 上面标了第 1 批的错误修复。
- **第 2 批**：vibe、角色参考、导演参考；图生图和局部重绘。
- **第 3 批**：SD 的 hires / ADetailer / LoRA 列表与认证；ComfyUI 工作流预设、报错、取消。
- **第 4 批**：标签库、翻译、tag 编辑页、替换规则、任务管理、流式预出图、token 统计；Imagen 等后端。

每批一个 commit，CI 绿了再进下一批。不碰查看器、诊断页、build.gradle.kts、Backup、CrashLog。

## 四、进度

- 第 1 批：插图页按工具重做（工具 → 模型 / 尺寸 / 质量档 → 出图参数抽屉 → 画风），NAI 模型、采样器、步数、scale、cfg rescale、噪点表、负面预设、质量词、分角色、尺寸档（标出扣 Anlas 的档）、出图间隔、Anlas；OpenAI 质量 / 风格、Gemini 图片大小；服务页去掉重复的出图参数。修了审计里的 #1 #2 #3 #6 #7 #8 和 A~E。测试 `ImageOverhaulTest`。
- 第 2 批（数据和请求层，界面待截图反馈）：
  - 参考图库 `ImageReferences`（`files/image-refs`）：图按 id 存，出图参数只记 id。V4 以后的 vibe 先调 `/ai/encode-vibe` 编码，结果按「图 + 模型 + 提取强度」缓存，同一张图不重复扣 Anlas。
  - vibe：多张，提取强度、参考强度、归一化开关；V3 直接发原图。
  - 角色 / 风格参考：NovelAI 的 director reference，模式「角色 / 风格 / 角色+风格」——其中「风格」就是这里说的导演参考；参考图按宽高比垫成 1024×1536 / 1536×1024 / 1472×1472；一次一张、不能和 vibe 同时用（同时设了只发角色参考）；V4.5 以前的模型直接报错。
  - 图生图 / 局部重绘：`ImageClient.generate(edit = ImageEdit(...))`，宽高跟底图走。NovelAI 走 img2img / infill（自动换 inpainting 模型），SD WebUI 走 /sdapi/v1/img2img（带 mask），OpenAI 走 /images/edits（蒙版换成透明通道），Gemini 把底图作为 inlineData（没有蒙版）。ComfyUI 等第 3 批工作流编辑。
  - 入口：`ImagePlugin.edit` / `ChatEngine.editIllustration`，新增版本、不覆盖原图。
  - 参考图库没进备份（不碰 Backup 的约束），记为后续。
  - 测试 `ImageEditTest`。
