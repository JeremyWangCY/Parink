# 插图：按生图后端分开做深

参考 st-chatu8（智绘姬）3.1.8 的**思路和参数结构**（作者声明禁止抄袭：没有复制代码，也没有复制它的 LLM 预设或提示词原文；GoRP 的规则、示例、负面词表都是自己写的）。

## 分类

`ImageApi.family` 把后端分成三类，画风模板、写法规则（`Illustrator.guide`）、权重语法（`PromptSyntax`）都按这三类分：

| 类 | 后端 | 写法 |
|---|---|---|
| `TAGS` | SD WebUI、ComfyUI | danbooru 标签，`(tag:1.2)`，`<lora:名:权重>` |
| `NOVELAI` | NovelAI | danbooru 标签，`{tag}` `[tag]` `1.2::tag::`，分角色栏 + 中心点 |
| `NATURAL` | OpenAI（gpt-image / DALL·E）、Gemini | 英文句子，没有权重和负面参数 |

## 差距表

| 后端 | 项目 | st-chatu8 怎么做 | GoRP 之前 | 本次 |
|---|---|---|---|---|
| 全部 | 画风模板 | 每个后端各自一套固定正负面 | 所有后端共用一套标签模板 | **做**：`Style.variants` 按三类各存一套；没写的从标签底子推（NAI 去质量词，自然语言转成风格句）；内置 5 套各写了 NAI 和自然语言版本 |
| 全部 | 写法规则 | 按后端切换不同的 LLM 预设 | `guide()` 每个后端一句话 | **做**：每类一份完整规则 + 示例（人物栏、位置、权重、LoRA、内容尺度），ComfyUI / OpenAI / Gemini 再补各自的注意事项 |
| 全部 | 权重/LoRA 换算 | 各后端各写一套，ComfyUI 改写成自家节点语法 | 不换算，模型写什么发什么 | **做**：`PromptSyntax.forApi` 在发出前统一换算，模型写哪种都能落到目标后端认的写法 |
| 自然语言 | 用上画风 | 自然语言后端有自己的风格描述 | `compose()` 直接丢掉画风 | **做**：风格句 + 画面 + 人物拼成一段；负面写成一句 `Avoid: …` |
| NovelAI | 质量词 | 按模型版本在客户端拼到正向末尾 | 质量词写死在模板开头，不分版本 | **做**：`naiQuality` 按 V3 / V4 full / 4.5·V5 分；模型设置里有「质量词」开关 |
| NovelAI | 负面预设 | Heavy / Light / Human / Furry / None，客户端拼接 | 无 | **做**：重 / 轻 / 人物 / 无四档（词表自己写的），Furry 不做（不是这个应用的主要场景） |
| NovelAI | 版本参数 | V5 用 params_version 4，其余 3；karras；cfg_rescale | 部分固定值 | **做**：params_version、noise_schedule（V5 不发）、cfg_rescale、ucPreset、qualityToggle、宽高按 64 取整 |
| NovelAI | 分角色 + 中心点 | v4_prompt / characterPrompts + centers | 已有 | 保持；规则里补了 source# / target# / mutual# 和中心点档位 |
| NovelAI | variety / SMEA | 有开关 | 无 | **不做**：V4 以后作用有限，设置页保持一屏 |
| NovelAI | vibe transfer、角色/导演参考 | 支持上传参考图 | 无 | **后续**：要做参考图管理和上传，量大 |
| SD WebUI | 步数 / CFG / 采样器 | 可配 | 写死 28 / 7.0 | **做**：模型设置里三个字段，留空用默认 |
| SD WebUI | LoRA | `<lora:名:权重>` 直传 | 能写但规则里没说 | **做**：规则里写明用法，只用玩家给过的文件名 |
| SD WebUI | hires fix、ADetailer、clip skip | 可配 | 无 | **后续**：依赖玩家装的扩展，先不进设置页 |
| ComfyUI | 工作流占位符 | %prompt% %seed% %steps% %cfg_scale% %sampler_name% 等 | %prompt% %negative% %width% %height% %seed% %model% | **做**：加 %steps% %cfg% %sampler%，内置流程也改用它们 |
| ComfyUI | LoRA | 靠第三方提示词节点认 LoRA 写法 | 内置流程里 LoRA 写法会被当成普通文字 | **做**：内置流程把 `<lora:…>` 拆成 LoraLoader 链；自己的工作流收原文，用认这种写法的节点即可 |
| OpenAI | 尺寸 | 固定几档 | 任意尺寸原样发，官方模型会 400 | **做**：gpt-image / dall-e-3 / dall-e-2 按宽高比就近取档，第三方模型原样发；设置页尺寸档按模型变 |
| OpenAI | response_format | — | 一律发 b64_json | **做**：gpt-image 不发（它不收这个参数） |
| Gemini | 宽高比 | aspectRatio / imageSize | 不发，总是方图 | **做**：`imageConfig.aspectRatio` 按尺寸就近取 |
| Gemini | Imagen 接口 | 支持 | 无 | **后续**：另一套接口和计费，等有人要再做 |
| OpenAI / Gemini | 内容被拒 | 靠越狱式提示词绕过 | 直接报错 | **做**：识别拒绝（OpenAI 的审核错误码、Gemini 的 blockReason / 安全类 finishReason），让文字模型改成含蓄版本重画一次，再拒就照常报错；改写只影响这次请求，记录里的提示词不变。**不做**越狱式绕过（原则上不做） |
| 全部 | img2img / inpaint | 支持 | 无 | **后续**：需要图片编辑界面 |
| 全部 | 标签数据库 / 补全 | 内置标签库 | 无 | **后续**：体积大，和插图 agent 的写法规则重复 |
| 全部 | 视频 | 部分后端支持 | 无 | **不做**：超出插图范围 |

### 补充对照（2026-11-07，对 3.1.9）

上表之外，st-chatu8 还有这些，GoRP 都还没有：

| 后端 | 项目 | st-chatu8 怎么做 | 建议 |
|---|---|---|---|
| NovelAI | 防 429 排队、出图间隔 | 请求串行排队，两张之间留间隔 | **已做**（claude/nai-queue）：同账户串行，间隔在服务设置里调（默认 3 秒），429 退避后重试一次 |
| NovelAI | 余额查询（3.1.9 新增） | 用 API key 查 Anlas | **已做**（claude/nai-queue）：服务设置页显示剩余 Anlas 可刷新（GET /user/subscription）；402 占位写明「Anlas 不足」 |
| 全部 | 任务管理 | 有出图任务列表，可看进度、取消 | 后续：和排队一起做时再看要不要面板 |
| 全部 | 流式预出图 | 正文还在流式输出时就开始画已写完的块 | 后续：现在落楼后才画 |
| 全部 | 提示词翻译、tag 编辑页、替换规则 | 中文转标签、单独编辑和锁定 tag、按规则替换词 | 后续：插图 agent 已经直接写英文标签，需求不强 |
| 全部 | token 统计 | 显示出图相关的 LLM 用量 | 后续：可并进现有用量面板 |
| SD WebUI | LoRA 列表、登录认证 | 从 WebUI 拉 LoRA 列表；支持 --api-auth | 后续 |
| ComfyUI | 可视化编辑工作流 | 在界面里改节点 | 不做：手机上不现实，导入 JSON 即可 |
| 其他 | runninghub、grok 等后端 | 支持 | 后续：有人要再接 |
| 界面 | 查看器双指缩放 | 支持 | 后续：查看器已改成全屏翻页，缩放还没有 |
| 其他 | AI 助手陪玩 | 有 | 不做：不属于插图 |

## 设置页

模型设置的插图部分按后端只显示有用的控件，一屏放完：

- 尺寸档：按后端和模型变（OpenAI 只给官方几档）；
- NovelAI：「质量词」开关、「负面预设」分段；
- NovelAI / SD WebUI / ComfyUI：步数、CFG 一行，采样器一行，留空用默认；
- 画风编辑：顶上分段切 SD 标签 / NovelAI / 自然语言，各自一套正负面。

## 测试

全部用合成数据：`PromptSyntaxTest`（换算）、`ImageFormatsTest`（尺寸、宽高比、拒绝识别、NAI 请求体、ComfyUI LoRA 链）、`IllustratorTest`（画风变体、自然语言拼接、各类规则）、`ImageClientAdaptTest`（自然语言的 Avoid）。

## 移植（claude/image-port，2026-11-10）

从 claude/image-overhaul 移过来、integrate 上原来没有的部分，按现有「绘画预设」结构加：

- 修复：重新抽卡的种子越界（统一走 `ImageOptions.seed()`，0~2³²-1）；插图索引先写临时文件再改名，坏索引挪到一边不当空表；同一局的读-改-写加锁；Furry V3 质量词按代际判断；噪点表进预设（留空 V3~V4.5 用 karras、V5 不发）；V4 以后的 vibe 先调 `/ai/encode-vibe` 编码，结果按图的内容 + 模型 + 提取强度缓存在参考图库。
- NAI：预设里可单选 NAI 模型、采样器和噪点表改成选项、「分角色」开关（关了人物并进整句）、尺寸档标出会扣 Anlas 的。
- 角色参考：类型分「画风（Vibe）/ 参考角色 / 参考风格 / 参考角色+风格」（参考风格就是导演参考），加保真度；只发第一张，垫到 1024×1536 / 1536×1024 / 1472×1472；和 vibe 不同发；V4.5 以前的模型直接报错。
- 参考图库 `ImageReferences`（`files/image-refs`）：相册选的图收进库，各套预设都能从库里挑；旧数据按路径照读。
- 图生图和局部重绘合成一套：`ImageClient.generate(edit = ImageEdit(...))`，原来的 `inpaint` 并进来。画布一笔不涂就是整张图生图。NovelAI 走 img2img / infill（换 inpainting 模型），SD WebUI 走 img2img，OpenAI 走 /images/edits，Gemini 把底图作为 inlineData（没有遮罩）；ComfyUI 还不支持。
- 去掉提示词上方「SD 标签 / NovelAI / 自然语言」那排分段，写法跟着生图模型那类后端走。
- 前端审计：N1 去掉「保存」菜单项，只留自动保存；N3 画布的笔画、笔刷、强度和正在涂的那张都进 saveable，转屏不丢；N6 导入导出的报错走 `Failures.of`。
- 测试：`ImagePortTest`；`ImageBackendsTest` 的参考图用例改成角色参考和 vibe 不同发。
