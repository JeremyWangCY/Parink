# GoRP 现状总清单（2026-11-12）

基线：`origin/integrate/20261105` @ `4ad7684`，版本 0.2.0（`versionCode = 200`）。目标：1.0。
验证口径：**设备** = 在模拟器 gorp35 上点过；**单测** = 只有 JVM 单测 / CI；**未验** = 两者都没有或只有代码阅读。
证据路径都在 `docs/ui-verify/`（`303f743`、`nai-timeout`、`9169787`、`workbench-top` 四个目录来自分支 `claude/ui-verify-303f743`，已并入本分支）。发版口径与打分见 `release-1.0.md`。

## 一、功能清单

### 对话
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| 一轮流程 构思 → 正文 → 审核 → 落楼 → 填表 ∥ 插件(插图)，无总结阶段 | 设备 | `20261112-9169787` 续测二：发一条消息跑完一轮，纪要表在第 5 层由填表写出（0 → 1 行） |
| 去掉总结后长对话记忆（纪要进下一轮提示词） | 单测 | 只有代码证据（`ChatEngine` 窗口 + `TableLights`）；提示词检查器每条只显示 160 字，设备上看不到纪要是否进了下一轮 |
| 候选行动 / 检定 / 骰子（1d100，三档难度） | 设备 | `docs/e2e/group1-20261106.md`、`release-1.0.md` §7.8–7.13；11-11 之后没复测 |
| 多版本、分支、搜索、阅读模式、导出导入 jsonl | 设备 | `release-1.0.md` §7.23–7.24；备份恢复见 `20261111-ba2dac9` |
| 转屏保留输入草稿 / 未保存离开有确认 | 设备 | `20261111-ba2dac9`、`20261112-9169787` |
| 宽屏三栏（对话列表 \| 对话 \| 变量与表格） | 设备 | `20261111-303f743`、`20261112-9169787` |
| 开 5 个不同对话后内存不增长 | 未验 | 测试库只有 1 条对话；同一对话进出 5 次 WebView / Activity 恒为 1（`ba2dac9`） |

### 卡库 / 卡设置
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| 导入、封面、空态引导 | 设备 | `release-1.0.md` §7.25（release 包） |
| 卡设置：表格行「《卡名》适配版」、没有「总结」行、没有「改造版」开关 | 设备 | `303f743`、`9169787` |
| 卡设置 → 模型页的「插图」行（分镜模型 / 勾 Skill / 本卡指引） | 未验 | 代码在 `CardSetupSheet.StagesSheet`（模型页最后一行）；两轮设备测试都在卡设置的「插图」开关块里找，没点进模型页，**入口位置与测试预期不一致**，不是缺功能 |
| 字数区间、未保存离开确认 | 设备 | `9169787` 写作条目返回确认 |

### 世界书
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| 对话世界书副本、条目开关、灯的形状 | 设备 | `release-1.0.md` §7.25（37 条）；`9169787` 世界书页导入图标 |
| 世界书两个入口合并 | 单测 | `release-1.0.md` §7.20 |

### 填表工作台
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| 初始化（7 步，无总结）、版本回滚 | 设备 | `303f743`；回滚 `release-1.0.md` §7.1 |
| 每表更新频率、未记录层数、行数；纪要表默认每 5 层 | 设备 | `303f743`、`9169787` |
| 单表清空（有确认框） | 设备 | `9169787`（检定建议表） |
| 手动填表界面与参数（选表、取最近 N 层、每 M 层一次请求） | 设备（只到界面） | 真执行没跑（要模型）；`manualFill` 靠单测 |
| 自动填表设置、「最新层不填表」 | 设备 | `303f743`、`9169787` |
| 弹层顶部显示不全（未初始化卡 + 横屏 + 键盘） | 设备 | `20261112-workbench-top`；模型编辑 / 方法编辑只有结构单测 |
| 初始化质量（约 14 分钟、约 117 万输入 token） | 设备 | `docs/e2e/group1-20261106.md`；成本是「不砍上下文」的取舍 |

### 插图
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| 设置 → 插图（预设选择器、等待时间 180 秒、无分镜指令框、OpenAI / NovelAI 项齐全） | 设备 | `ba2dac9`、`303f743`、`9169787` |
| SD WebUI / ComfyUI 的插图设置页 | 未验 | 只到「新建连接」编辑页 |
| 真实出图（NovelAI，经代理） | 设备 | `nai-timeout`（修后 75 秒内出图）、`9169787` 续测四（1024×1024 成功） |
| 插图查看页：打开、四个操作、参数脱敏、删除二次确认、下载到相册 | 设备 | `9169787` 续测四 |
| 重新生成进历史、左右滑历史版本、设为当前、停止后立刻重试 | **未验** | 要再出一张图（用额度），代理不稳没点；只有 `IllustrationPages` 等单测 |
| 失败详情（可展开、可复制、已脱敏、试过的地址） | 设备 | `9169787` 续测二 |
| 失败卡片上点「删除」 | **未验** | 设备上点了没反应，待查 |
| 出图超时 / 取消（等待时间 60–300 秒、停止同时取消 HTTP） | 设备（超时）/ 单测（取消） | 超时：`nai-timeout`；取消只有 MockWebServer 单测 |
| NovelAI 镜像站兼容 | 单测 | `NovelAiMirrorTest`；`nai-timeout` 说明本地假镜像场景没在设备上跑 |
| 内置「NAI V5 提示词」只对 NovelAI 生效 | 单测 + 文案 | 设备上只验证了文案（`9169787`） |
| 插图阶段 Skill、阶段条目开关 | 单测 | 开关 / 内置不可删 / 旧卡全开有单测；设备上只看到「写作 → 插图」里的内置条目 |
| 查看参数里的模型名（5-full）与设置页（4.5-full）不一致 | 待查 | `9169787` 续测四，原因不明 |

### 设置
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| 写作阶段标签（正文 / 评审 / 构思 / 填表 / 插图 / 剧本）无总结 | 设备 | `303f743`、`9169787` |
| 模型编辑、选服务商面板转屏保留 | 设备 | `9169787` 续测（`4ad7684`） |
| 带搜索的选择器（搜索 / 无结果 / 转屏保留搜索词） | 设备（服务商选择器） | 模型选择器是同一组件，没单独测 |
| 备份 / 恢复、签名断层、R8 包 | 设备 | `ba2dac9`、`release-1.0.md` §7.24–7.25 |
| 许可证、隐私入口 | 设备 | `release-1.0.md` §6.3 |

### 界面风格与图标
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| 手札风格：固定浅色，系统开深色仍浅色 | 设备 | `303f743`、`9169787` |
| 统一主题 token + `DesignRulesTest` / `PaletteTest` 约束 | 单测 | CI |
| 自绘图标集（含第二色板）、桌面图标 | 设备 | `9169787`（桌面图标、导入图标）；全站逐页核对没做 |
| 触控 48dp、动效 token | 设备 | `walkthrough-2026-11-07.md`；手札改造后没整套重走 |

### 出图后端
| 项 | 状态 | 证据 / 备注 |
|---|---|---|
| NovelAI（官方、经代理） | 设备 | 同上 |
| NovelAI 镜像 | 单测 | |
| OpenAI 兼容（gpt-image） | 单测 | 设备上只看过设置页 |
| SD WebUI / ComfyUI / Gemini | 单测 | 设备上未连真实服务 |

## 二、已知问题与小尾巴

| # | 内容 | 状态 | 优先级 |
|---|---|---|---|
| 1 | 纪要表 0 行点「清空」没弹确认框 | 原因已查：0 行时按钮是禁用的，但文字仍盖成红色，看起来能点。修复在分支 `claude/fix-disabled-danger-action`（1 个提交，带结构单测），**未合入 integrate，CI 状态本次没核对** | 重要（合入即可） |
| 2 | 插图重新生成进历史 / 左右滑 / 设为当前 / 停止后重试，设备上没测 | 需要网络稳定时出 1–2 张图（有额度成本） | 阻塞 1.0 |
| 3 | 失败卡片「删除」点了没反应 | 待查 | 重要 |
| 4 | 去掉总结后长对话记忆，只有代码层证据 | 需要有纪要行的长对话，在设备上看提示词全文 | 阻塞 1.0 |
| 5 | B9 楼层 WebView 滚出屏幕就 `destroy()`，滚回重载（`CardFrame.kt:85`） | 未修，见 `frontend-audit.md`（分支 `claude/frontend-audit`，已并入本分支） | 可选 |
| 6 | B15 对话页菜单项过多（审计时 15 项），建议收成「看」「读」两段 + 「更多」 | 未做，要产品确认形态 | 可选 |
| 7 | 检定难度 1–40 与属性 100 的刻度问题 | 已由难度门槛制收口：检定面板现在是「普通 / 困难 / 极难」三档，门槛由 `DiceCommands.Difficulty.threshold` 按属性算（`CheckPanel.kt`，`release-1.0.md` §7.8）；`walkthrough-2026-11-07.md` 里「未动」的记录已过期 | 已解决，无设备复测 |
| 8 | 内置 NAI V5 提示词只验证了文案 | 补一次 NovelAI 与非 NovelAI 后端的提示词对比（可看提示词检查器或单测） | 可选 |
| 9 | 查看参数的模型名与设置页不一致 | 待查 | 重要 |
| 10 | 弹层开着转屏：工作台弹层会被重建关掉（模型编辑 / 选择器已保留） | 未改 | 可选 |
| 11 | 正式 release keystore 与四个 GitHub Secrets | 本次没能核对（`gh secret list` 网络失败）；没配时 CI 出的是未签名包 | 阻塞 1.0 |
| 12 | release 包 + 真实模型的全流程回归与同签名覆盖升级 | `release-1.0.md` §7.25 说明当时没有可用 Key；之后只在 debug 包上跑过一轮 | 阻塞 1.0 |
| 13 | `origin/main` 还是初始提交，所有工作在 `integrate/20261105` | 发版前要定怎么回到 main | 重要 |
| 14 | 分支 `claude/ui-recheck-fixes`、`claude/image-overhaul` 未合入 | 见第三节 | 重要（先确认是否过期） |
| 15 | `material-icons-extended` 仍在依赖里，代码已不再引用 `Icons.*` | 去掉能再缩包体 | 可选 |
| 16 | 封面异步加载卡片墙会跳、冷启动 3 秒（旧基线） | 冷启动 release 包实测 0.85 秒（`release-1.0.md` §6.3）；封面占位没做 | 可选 |
| 17 | 少数卡自带 EJS 写法引擎不支持，降级成静态文字 | 已知限制 | 可选 |

## 三、可清理（只列，没执行）

### 已合入 integrate 的 `claude/*` 远程分支（49 个）
建议动作：**确认无人使用后删除远程分支**（本任务不删）。
`backup-crash` `candidates-4` `chat-fixes` `drop-summary-stage-eead4b` `ejs-fixups-d8acb0` `engine-batch2` `engine-fixes` `engine-recheck` `fe-pack0`–`fe-pack5` `fix-nai-body-timeout` `fix-picker-rotation` `fix-sheet-ime` `frame-fixes` `frame-local-e198d7` `icons-color` `icons-redesign` `illust-viewer` `image-backends` `image-failure-detail` `image-feedback` `image-port` `image-stage-skill-a30e11` `image-timeouts-audit` `init-fixes` `merge-all` `merge-all-2` `merge-all-3` `nai-mirror-compat` `nai-queue` `release-audit` `release-eng` `searchable-picker-76ff7d` `sheet-anchor` `sheet-height` `stage-entry-toggles` `stage-prompts-edit-bdadcf` `style-shouzha-4a8072` `table-sqlite-96f216` `ui-pass-chat` `ui-pass-settings` `ui-recheck-2` `ui-verify-20261111` `workbench-ui-5b96da` `workbench-verify-merge`

### 还没合入的 `claude/*`
| 分支 | 内容 | 原因 / 建议动作 |
|---|---|---|
| `fix-disabled-danger-action` | 禁用的 danger 按钮不再盖红色（问题 1） | 刚做完；确认 CI 绿后合入 |
| `ui-verify-303f743` | 验收记录（11-11 ~ 11-12 四个目录） | 文档已并入本分支；本分支合入后可删 |
| `frontend-audit` | `docs/frontend-audit.md`（4 个提交，纯文档） | 已并入本分支；合入后可删 |
| `image-overhaul` | 插图大修第 2 批（vibe、角色 / 风格参考、图生图、局部重绘），2 个提交，改 18 个文件 | integrate 上已有 vibe / 参考图 / 局部重绘（走 `image-port` 另一条线），疑似被取代；**先对照再决定，别直接合** |
| `ui-recheck-fixes` | 对话预览取最近有正文的楼层、重复「内置」标等，2 个提交（11-10） | 之后 integrate 改动很大，可能已过期或冲突；评估后合或删 |

### 其他远程分支
`origin/main`（初始提交，见问题 13）、`origin/web-plugin`（联网插件旧线，建议确认已被 `plugin/WebPlugin.kt` 取代后删除）。

### 本地 `.claude/worktrees/`（在 `C:\Users\Laptop\GoRP\.claude\worktrees\`）
| 目录 | 大小 | 建议动作 |
|---|---|---|
| `drop-summary-stage-eead4b` | 5.5 MB | 分支已合入；可 `git worktree remove` |
| `ejs-fixups-d8acb0` | 76 MB | 分支已合入；可移除 |
| `frame-local-e198d7` | 87 MB | 检出的是 `searchable-picker-76ff7d`，已合入；可移除 |
| `stage-prompts-edit-bdadcf` | 241 MB | 已合入；可移除（最大） |
| `table-sqlite-96f216` | 32 MB | 检出的是 `icons-color`，已合入；可移除 |
| `workbench-ui-5b96da` | 231 MB | 检出的是 `stage-entry-toggles`，已合入；可移除 |
| `default-sheets-draft.json`（40 KB）、`fa.md`（20 KB） | 零散文件 | 内容确认没用后删 |

### 仓库外的其他 worktree（`git worktree list`）
`C:\Users\Laptop\GoRP-audit`（`frontend-audit`）、`-cardload`、`-dice`、`-edit`、`-fe5`、`-feedback`、`-fork`、`-gallery`、`-image`（`image-overhaul`）、`-naifix`（`fix-disabled-danger-action`）、`-opening`、`-pack0`、`-pack1`、`-port`、`-reading`、`-state`、`-tables`、`-ui`、`-uiverify`、`-uiverify2`、`-web`，以及临时目录下一个 `m3` 游离 HEAD。建议动作：已合入分支的移除；`-naifix`、`-image`、`-audit` 等对应分支未合入，**留到分支处理完**。另有 `GoRP-tidy`（本次整理用）。

### 主仓库根目录的杂物
`*.png`（b1–h4、w1–w9 等约 70 张截图）、`wb_*.json`、`gorp_panel.png`、`hs_err_pid*.log`：已被 `.gitignore` 忽略，不影响仓库；建议动作：人工确认后删除。工作区里还有 5 个被删的 `docs/ui-verify/*.md`（`D` 状态，未提交）和未入库的 `docs/design-explore/*.html`：前者建议 `git checkout` 恢复，后者是设计稿，见 `docs/README.md`。
