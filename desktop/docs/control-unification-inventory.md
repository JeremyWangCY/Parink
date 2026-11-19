# Desktop 控件统一清查表（Issue #16 补完）

范围：`/workspace/GoRP-wt-16/desktop/src/` 全部产品页面、弹窗与抽屉组件（非测试 `.ts` / `.tsx` / `.css`）。

## 一、统一控件体系（按语义分类）

| 语义类别 | 统一组件 | 实现文件 | ARIA / 键盘行为 | 禁止残留 |
|---|---|---|---|---|
| 独立布尔开关 | `Switch` | `desktop/src/components/Switch.tsx` | `<button type="button" role="switch" aria-checked>`；`Enter` / `Space` 切换；禁用态不触发 `onChange` | 原生 `input[type="checkbox"]` |
| 单选下拉选择 | `Select` | `desktop/src/components/Select.tsx` | `role="combobox"` + portal `role="listbox"` / `role="option"`；`ArrowUp` / `ArrowDown` / `Home` / `End` / `Enter` / `Space` / `Escape` | 原生 `<select>` |
| 破坏性 / 覆盖确认 | `ConfirmDialog` (`useConfirm`) | `desktop/src/components/ConfirmDialog.tsx` | `role="alertdialog"` `aria-modal="true"`；取消按钮位于首位且带 `data-default-action="cancel"`，打开即默认聚焦取消；`Tab` 焦点环回；`Escape` 与点击遮罩均安全返回 `false` | `window.confirm` / `window.alert` |
| 多选分组勾选 | `MultiSelect` | `desktop/src/components/MultiSelect.tsx` | `role="listbox"` `aria-multiselectable="true"` + `<button role="option" aria-selected>`；`ArrowUp` / `ArrowDown` / `Home` / `End` 跳过禁用项移动焦点；`Enter` / `Space` 切换选中 | 原生 `input[type="checkbox"]` |

## 二、逐页 / 逐面板控件清查（无同页混用）

| 页面 / 面板 | 源码位置 | 开关（Switches） | 单选（Choice Selects） | 确认（Confirms） | 多选（Multi-Selects） | 同页一致性核验 |
|---|---|---|---|---|---|---|
| 主壳层（`App`） | `desktop/src/App.tsx` | — | 开场白选择弹窗（列表按钮组，非 `<select>`） | `ConfirmDialog`：删除角色卡（`deleteCard`）、删除后续楼层（`deleteAfter`）、创建分支（`forkFrom`） | — | 全部破坏性操作统一经 `ConfirmProvider` / `useConfirm()` 确认 |
| 全局顶栏（`TopBar`） | `desktop/src/components/TopBar.tsx` | — | 带搜索的生成模型浮层（`role="dialog"` + `role="listbox"`） | — | — | 无原生 `<select>` / checkbox |
| 侧栏（`Sidebar`） | `desktop/src/components/Sidebar.tsx` | — | 角色卡 / 对话列表切换 | `ConfirmDialog`：删除对话（`removeChat`）；删除角色卡回调 `App.deleteCard` | — | 同页删除操作均走 `ConfirmDialog` |
| 主聊天区与插图条（`ChatView` / `IllustrationStrip` / `IllustrationDrawer`） | `desktop/src/components/ChatView.tsx` | — | 楼层「更多操作」动作菜单（按钮列表） | `ConfirmDialog`：删除插图（`IllustrationStrip.remove`）；「删除后续」「创建分支」经 `App` 走 `ConfirmDialog` | — | 楼层与插图破坏性操作全部走 `ConfirmDialog` |
| 右侧检查器（`Inspector`） | `desktop/src/components/Inspector.tsx` | —（`StatusLight` 为表格蓝/绿状态灯） | Tab 切换；「重填」打开 `SheetRefillDialog` | — | — | 无原生 checkbox / `<select>` / `window.confirm` |
| 单表重填弹窗（`SheetRefillDialog`） | `desktop/src/components/SheetRefillDialog.tsx` | — | `Select`：使用模型 | — | — | 仅用 `Select` |
| 角色卡工坊 · 基础 / 正则 / 高级 JSON | `desktop/src/components/CardStudio.tsx` | — | — | — | — | 纯表单与 JSON 编辑 |
| 角色卡工坊 · 卡级设置 | `desktop/src/components/CardStudio.tsx` | `Switch`：检定规则注入、落楼后自动配图 | `Select`：叙述人称、5 个分阶段模型（构思/正文/填表/评审/插图） | — | — | 全部布尔项为 `Switch`，全部枚举项为 `Select` |
| 角色卡工坊 · 世界书 | `desktop/src/components/CardStudio.tsx` + `WorldEntryFields.tsx` | `Switch`：递归扫描；条目 4 项布尔标志（启用、常驻、需要次关键词、忽略预算） | `Select`：条目位置、条目角色 | — | `MultiSelect`：附加世界书绑定列表（主世界书默认选中且 `disabled`） | 同页所有独立布尔标志统一为 `Switch`，多选绑定集统一为 `MultiSelect`，无原生 checkbox |
| 世界书库 · 条目页 | `desktop/src/components/WorldbookLibrary.tsx` + `WorldEntryFields.tsx` | `Switch`：条目 4 项布尔标志（启用、常驻、需要次关键词、忽略预算） | `Select`：条目位置、条目角色 | `ConfirmDialog`：删除世界书（`deleteBook`） | — | 与角色卡内置世界书共用 `WorldEntryFields`，无两套控件 |
| 世界书库 · 绑定关系页 | `desktop/src/components/WorldbookLibrary.tsx` | — | — | `ConfirmDialog`：删除世界书（`deleteBook`） | `MultiSelect`（`variant="card"`）：角色卡附加绑定勾选（主世界书卡片禁用并展示对话列表） | 与角色卡工坊世界书绑定共用 `MultiSelect` |
| 设置中心 · 模型（`ModelsPanel`） | `desktop/src/components/SettingsCenter.tsx` | — | `Select`：协议、生图尺寸、语音厂商（模型名输入保留 `<datalist>` 文本联想） | `ConfirmDialog`：删除文本模型（`删除模型`） | — | 枚举选择统一 `Select`，删除模型统一 `ConfirmDialog` |
| 设置中心 · 预设（`PresetsPanel`） | `desktop/src/components/SettingsCenter.tsx` | `Switch`：每条 prompt 启用开关 | 预设列表点击切换 | `ConfirmDialog`：删除预设 | — | 布尔启用全部为 `Switch` |
| 设置中心 · 表格（`SheetsPanel`） | `desktop/src/components/SettingsCenter.tsx` | —（`StatusLight` 为蓝/绿状态灯） | 模板列表；重填使用 `SheetRefillDialog`（`Select`） | `ConfirmDialog`：删除表格模板 | — | 状态灯与确认弹窗语义清晰分离 |
| 设置中心 · 插图（`IllustrationPanel`） | `desktop/src/components/SettingsCenter.tsx` | `Switch`：启用插图 | `Select`：图片后端、图片尺寸、采样步数、CFG、采样器、归属后端、风格尺寸 | — | — | 全部枚举下拉为 `Select`，开关为 `Switch` |
| 设置中心 · 写作（`WritingPanel`） | `desktop/src/components/SettingsCenter.tsx` | `Switch`：启用审稿 | `Select`：Skill 阶段 | — | `MultiSelect`：阶段 Skill 启用列表（自定义 Skill 行保留右侧删除按钮，跨阶段启用项独立保留） | 独立布尔开关用 `Switch`，阶段 Skill 多选集合用 `MultiSelect`，无原生 checkbox |
| 设置中心 · 插件（`PluginsPanel`） | `desktop/src/components/SettingsCenter.tsx` | `Switch`：左侧内置插件（剧本、插图、骰子工具、记录表工具）与右侧插件列表（含 `web-search` 及自定义插件） | 点击插件名按钮加载源码（与 `Switch` 分离，不嵌套 `<label>`） | — | — | **同页左侧内置插件与右侧插件列表 100% 统一为 `Switch`**，消除原混用 |
| 设置中心 · 用户（`UserPanel`） | `desktop/src/components/SettingsCenter.tsx` | — | — | — | — | 纯文本输入 |
| 设置中心 · 通用（`GeneralPanel`） | `desktop/src/components/SettingsCenter.tsx` | `Switch`：流式输出、发送时自动滚动到底部、MVU 变量、长期记忆、记录表 | `Select`：默认对话模型、默认生图服务、默认语音服务、主题 | — | — | 全部开关为 `Switch`，全部选择为 `Select` |
| 设置中心 · 用量（`UsagePanel`） | `desktop/src/components/SettingsCenter.tsx` | — | — | — | — | 只读数据展示 |
| 设置中心 · 图库（`GalleryPanel`） | `desktop/src/components/SettingsCenter.tsx` | — | `Select`：图片服务 | — | — | 无混用 |
| 设置中心 · 关于与选择性导出（`AboutPanel` + `ExportPanel`） | `desktop/src/components/SettingsCenter.tsx` + `ExportPanel.tsx` | — | — | `ConfirmDialog`：恢复全量备份（`restoreBackup`）、导出所选内容（`exportSelected`） | `MultiSelect`：选择性导出 5 类数据（设置、文本 / 对话、插图、API 配置、角色卡） | 导出多选集合使用 `MultiSelect`，导出/恢复前均走 `ConfirmDialog` |
| 角色卡工作台（`Workbench`） | `desktop/src/components/Workbench.tsx` | — | `Select`：工作台模型 | — | — | 无混用 |
| 剧情工具（`StoryPanel`） | `desktop/src/components/StoryPanel.tsx` | — | `Select`：剧情线程状态、线索状态 | — | — | 同页两处状态选择均使用 `Select` |
| 骰盘（`DicePanel`） | `desktop/src/components/DicePanel.tsx` | — | `Select`：检定难度 | — | — | 无混用 |
| 正文评审（`ReviewDialog`） | `desktop/src/components/ReviewDialog.tsx` | — | — | — | — | 只读对照与操作按钮 |

## 三、`confirm()` 全调用路径与单测覆盖清单

全部 11 处 `confirm()` 调用点均已由 `desktop/src/components/ConfirmCallSites.test.tsx` 通过隔离 mock 数据覆盖（验证默认聚焦取消、安全取消方式 `取消按钮 / Escape / 点击遮罩` 不触发后续操作，以及确认后正确调用对应 API）：

1. `App.tsx` `deleteCard`（删除角色卡）
2. `App.tsx` `deleteAfter`（删除后续楼层）
3. `App.tsx` `forkFrom`（从楼层创建分支）
4. `Sidebar.tsx` `removeChat`（删除对话）
5. `ChatView.tsx` `IllustrationStrip.remove`（删除插图）
6. `ExportPanel.tsx` `exportSelected`（导出所选备份）
7. `WorldbookLibrary.tsx` `deleteBook`（删除世界书）
8. `SettingsCenter.tsx` `PresetsPanel` `onDelete`（删除预设）
9. `SettingsCenter.tsx` `SheetsPanel` `onDelete`（删除表格模板）
10. `SettingsCenter.tsx` `ModelsPanel`（删除模型配置）
11. `SettingsCenter.tsx` `AboutPanel` `restoreBackup`（恢复全量备份）
