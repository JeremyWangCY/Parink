# docs 索引

先看 [STATUS.md](STATUS.md)（现状总清单）和 [release-1.0.md](release-1.0.md)（离 1.0 还差什么）。代码层的组件说明在仓库根的 `NOTES-components.md`，改动记录在 `CHANGELOG.md`。
文件不移动、不删除（别处有引用）；过期的在下面标「已过期」。

## 发版
| 文件 | 内容 |
|---|---|
| [STATUS.md](STATUS.md) | 按模块的功能清单（设备验证过 / 仅单测 / 未验证）、已知问题、可清理的分支与目录 |
| [release-1.0.md](release-1.0.md) | 1.0 打分、R1–R16、阻塞项、建议执行顺序；下半部分是 11-05 ~ 11-10 的历史审计与落地记录 |
| [licenses.md](licenses.md) | 第三方许可证清单（App 内同一份在 `assets/licenses.txt`） |
| [privacy.md](privacy.md) | 隐私说明（App 内「设置 → 通用 → 隐私」同一份） |

## 验收记录（`ui-verify/`，按时间）
| 文件 / 目录 | 内容 |
|---|---|
| [ui-verify/20261112-9169787/](ui-verify/20261112-9169787/README.md) | **最新**：整体回归，含真实出图、查看页、失败详情、转屏保留搜索词、纪要由填表写出 |
| [ui-verify/20261112-workbench-top/](ui-verify/20261112-workbench-top/README.md) | 填表工作台弹层顶部显示不全：复现、根因、修后 |
| [ui-verify/20261111-nai-timeout/](ui-verify/20261111-nai-timeout/README.md) | NovelAI 出图超时定位与实测 |
| [ui-verify/20261111-303f743/](ui-verify/20261111-303f743/README.md) | 升级覆盖、手札浅色、适配版表格、填表工作台、宽屏三栏 |
| [ui-verify/20261111-ba2dac9/](ui-verify/20261111-ba2dac9/README.md) | 备份换签名恢复、转屏保留、插图设置；丢稿确认转屏消失的失败项（已修） |
| [e2e/group1-20261106.md](e2e/group1-20261106.md) | 第 1 组实测（怪谈社 × Izumi）：初始化全流程与落楼 |
| [ui-verify/walkthrough-2026-11-07.md](ui-verify/walkthrough-2026-11-07.md) | 控件走查 A/B/C 分级；其中「检定难度 1–40 未动」已过期，见 STATUS 问题 7 |
| [ui-verify/walkthrough-2026-11-06.md](ui-verify/walkthrough-2026-11-06.md) | 全流程走查 |
| [ui-verify/report.md](ui-verify/report.md) | 初始化界面截图验证；**面板高度 ≤ 2/3 屏的验收项已作废**（文内自述） |
| ui-verify/layout-light-steps.xml | 11-06 的 UI 树抓取 |

截图是 `.png`，被 `.gitignore` 忽略，不入库；README 里的截图名只在做记录的机器上能找到。

## 审计
| 文件 | 内容 |
|---|---|
| [audit/requirements-checklist.md](audit/requirements-checklist.md) | 11-05 需求清单（120 条）。**已过期**：状态以 STATUS.md 与 release-1.0.md 为准，仍可用来查需求来源 |
| [frontend-audit.md](frontend-audit.md) | 前端逻辑审计（A/B/C 分级，B9 WebView、B15 菜单等）。基线 `19b2ec8`，之后的修复未回填；内容来自分支 `claude/frontend-audit`（未合入 integrate） |

## 设计
| 文件 | 内容 |
|---|---|
| [workbench-prompts.md](workbench-prompts.md) | 初始化任务提示词改动前后对照。部分写于去掉总结之前，步骤数以 `NOTES-components.md`「初始化工作台」为准 |
| [ejs-adapt.md](ejs-adapt.md) | EJS 适配情况。**部分过期**：第 23、62、66 行仍提「总结」阶段，该阶段已于 11-11 删除，其余有效 |
| `../NOTES-components.md` | 各组件做什么、关键文件、验证、缺口（以代码为准，持续更新） |
| `../NOTES-helper-scripts.md` | 酒馆助手脚本层实现细节 |
| `design-explore/` | **设计稿目录，不入库**（`A-moju.html`、`B-mujian.html`、`C-zhongduan.html`、`D-shouzha.html` 等只在本机）；唯一入库的是 [design-explore/icons/REVIEW.md](design-explore/icons/REVIEW.md)（图标两轮评审记录） |

## 后端 / 出图
| 文件 | 内容 |
|---|---|
| [image-backends.md](image-backends.md) | 按生图后端（标签类 / NovelAI / 自然语言类）分开做深的差距表。基线较早；超时、取消、失败详情、镜像兼容见 `NOTES-components.md` 对应小节 |
| [ui-verify/20261111-nai-timeout/](ui-verify/20261111-nai-timeout/README.md) | NovelAI 超时根因与镜像说明 |

## 前端
| 文件 | 内容 |
|---|---|
| `../NOTES-components.md`「配色与排版约定」 | 手札风格、主题 token、图标色板、`DesignRulesTest` |
| [ui-verify/emil-audit-2026-11-07.md](ui-verify/emil-audit-2026-11-07.md) | 动效与界面细节审计（Motion token 的来由） |
| [frontend-audit.md](frontend-audit.md) | 同上，前端逻辑 |

## 交接记录（历史）
| 文件 | 内容 |
|---|---|
| [handoff-20261107-012029.md](handoff-20261107-012029.md) | **已过期**：11-07 的全页走查与动效交接；当时分支状态不再成立，现状见 STATUS.md |
| [handoff-20261105-083037.md](handoff-20261105-083037.md) | **已过期**：11-05 阶段 Skill 与初始化改造交接（main 分支 `3cecdbb` 时的状态） |
