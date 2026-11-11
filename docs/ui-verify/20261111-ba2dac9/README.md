# 模拟器回归 integrate ba2dac9（2026-11-11，gorp35，1080x2400）

测的是 CI run 42847449837（success）的 app-debug.apk。只在测试卡「怪谈社」上操作，没有填过任何 API Key。

## 备份与换签名
- 旧包是另一把 debug 签名，`adb install -r` 报 INSTALL_FAILED_UPDATE_INCOMPATIBLE。
- 用户在会话里明确同意后：App 内「设置 → 通用 → 备份全部数据」导出 GoRP-20261111-0107.zip（10,816,784 字节），
  adb pull 到本机，`python -I` 核对：testzip 通过、34 个条目、15 个 json 全部可解析。
- 卸载 dev.gorp.app，装 CI debug 包，「从备份恢复」。
- 恢复后：角色卡 3 张、对话 1 条（怪谈社，3 楼），与备份一致；模型配置（3 条）也在。
- 模型列表三条都显示「未填 Key」：Key 不在备份里，待用户重填。

## 结果

| 项 | 结果 | 截图 |
|---|---|---|
| 整库备份导出、拉回、可解析 | 通过 | - |
| 卸载换包后恢复，卡/对话数量一致 | 通过 | restore-cards.png, restore-chats.png |
| 对话页转屏（竖→横→竖）保留输入框草稿 | 通过 | rotate-landscape-draft.png, rotate-back-portrait-draft.png |
| 弹层转屏保留（模型编辑弹层，含未保存草稿 163841） | 通过 | model-editor-rotate-landscape.png, model-editor-rotate-back-draft-kept.png |
| 未保存修改离开有确认：返回键 | 通过，弹「放弃未保存的改动？」 | discard-confirm-on-back.png |
| 未保存修改离开有确认：点弹层里的「取消」按钮 | 直接关闭、不确认（显式丢弃按钮，视为设计如此，需产品确认） | - |
| 丢稿确认框转屏后保留 | **失败**：转屏后确认框消失，编辑弹层和草稿还在 | discard-confirm-lost-on-rotate.png |
| 插图设置：OpenAI 系（gpt-image-1，跟随默认） | 通过，页面项齐全 | ill-openai-default.png |
| 插图设置：NovelAI | 通过，NAI 专属项齐全（NAI 模型、步数、提示词强度、采样器、噪点表、质量词、负面预设、透明背景、福瑞数据集、分角色、提示词重缩放、参考图） | ill-nai-top.png, ill-nai-bottom.png |
| 插图设置：SD WebUI / ComfyUI | 只验证到「新建连接」的模型编辑页（127.0.0.1:7860 / :8188，ComfyUI 多「工作流」项），**没保存**，没有进到插图设置页 | ill-sd-webui-model-editor.png, ill-comfyui-model-editor.png, model-connection-kinds.png |
| 连开 5 次对话后不增长 | 间接通过：5 次进出同一对话，WebViews 恒为 1，Activities 恒为 1，ViewRootImpl 恒为 1。`dumpsys meminfo` 没有 ViewModel 计数，**没能直接数 ViewModel 实例** | - |

## 失败项与修复
- **丢稿确认框转屏后消失**：`EditSheet`（ui/settings/Kit.kt）和 `ContentPage`（ui/theme/ContentPage.kt）里问话状态 `asking`
  用的是 `remember`，转屏重建后回到 false。草稿本身不丢，不会丢数据，但用户按了返回、正看着确认框时转屏，框就没了，要再按一次。
  修复：两处都改成 `rememberSaveable`（Boolean，进 Bundle 安全）。分支 claude/ui-verify-20261111，等 CI 验证。

## 未验证
- 图库跳楼落点：没有找到新包里图库的入口（旧抽屉有「图库」，新包是设置页，设置页里没有），没测。
- 宽屏三栏：2400x1080 横屏只看到「卡库 + 对话/设置」两栏，没有出现第三栏；不确定是设计如此还是窗口不够宽，需要看设计稿。
- 开 5 个**不同**对话：测试库里只有 1 条对话，所以只测了同一条反复进出。
- 插图设置页下的 SD WebUI / ComfyUI：需要先真的保存这两种模型并在插图设置里选中，会改动模拟器上的配置，这次没做。
- 凡要真实出图或调模型的步骤：没有 Key，做不了。

## 观察
- 抽屉在新包里变成了「设置」页（卡库/对话页左上角的齿轮）。点击坐标别写死，旧脚本里「抽屉 → 模型」会误入别的页。
- 插图设置页里的下拉是插图预设模板（默认、Trip、水彩、写实……），生图工具由「生图模型」一行选。
