# Round B · 独立评审评分标准（Judge 用，固定不变）

评审对象：`C:\Users\Laptop\GoRP-optimize` 当前源码树 + 安装包 + 测试/构建日志。
对齐基线：`C:\Users\Laptop\GoRP`（Android Kotlin，只读）。
原始需求：把 Android 版 GoRP 完整移植成 Windows 桌面版，功能对等、真实可用、可回灌 Android 的数据格式。
上一轮已采纳基线得分 0.80（correctness 0.82 / robustness 0.75 / quality 0.82），基线提交 `a3213c4`。

## 总分

`total = 0.40 × correctness + 0.30 × robustness + 0.30 × quality`

达标线：`total >= 0.90` **且** `blocking_issues` 为空。否则不得判定通过。

## correctness（权重 0.40）

逐项打分（每项 0/0.5/1，加权平均）：

| 子项 | 权重 | 满分标准 |
| --- | --- | --- |
| C1 生成工具循环 | 0.20 | 请求体按协议带 tools；能解析 tool_calls 并回灌结果继续请求；多轮有上限与去重；联网/读网页工具与插件 manifest tools 都能进入循环 |
| C2 回复标签语义 | 0.15 | content/options/status/recap/think 正确解析渲染；options 变可点候选并能填入输入框 |
| C3 上下文治理 | 0.10 | 有窗口轮数 + 字符预算，整层裁剪不截半，长对话不整段直塞 |
| C4 阶段编排 | 0.15 | 顺序对齐 Kotlin（构思→正文→评审→落楼→变量结算→到期填表含纪要），无独立总结阶段；plan_turn/update_tables 真正可达 |
| C5 卡级设置与死命令 | 0.15 | 窗口/篇幅/人称/检定/阶段模型可存可改并进入请求；export_card、set_card_cover、delete_chat、delete_after 有真实 UI 入口 |
| C6 插件系统 | 0.10 | manifest tools 保留并派发；骰子/记录表/联网开关真实生效或已移除；启用/禁用可操作 |
| C7 数据与用量 | 0.10 | 用量统计真实落库可展示；对话重命名/删除可用；自动配图/图库聚合可用 |
| C8 与 Kotlin 契约一致性 | 0.05 | 关键语义（标签、阶段、纪要频率、人称/篇幅）与 Kotlin 实现方向一致，不复刻冲突逻辑 |

## robustness（权重 0.30）

| 子项 | 权重 | 满分标准 |
| --- | --- | --- |
| R1 备份恢复事务 | 0.25 | 恢复前后有可回滚快照；cards 目录与 DB 同生命周期；失败不丢原数据；有单测证明 |
| R2 失败处理 | 0.20 | 生成/工具/插件/外网失败有明确错误事件且不丢已落库内容；不 panic；超时可控 |
| R3 测试与构建证据 | 0.25 | `cargo test --workspace` 与前端 tsc/build 日志**晚于**最后一次源码修改；NSIS 安装包用当前树重打并留日志 |
| R4 数据安全 | 0.15 | 不改用户数据库/备份目录；迁移与老库兼容（ensure_column/SCHEMA 幂等） |
| R5 外部依赖标注 | 0.15 | NAI 4.5 / TTS 未实测项标 UNVERIFIED 且保留真实 HTTP/连接错误证据，不做假成功 |

## quality（权重 0.30）

| 子项 | 权重 | 满分标准 |
| --- | --- | --- |
| Q1 可维护性 | 0.25 | 模块边界清晰（agent/webtools/tags 等职责单一）；无重复实现；无 `#[allow(dead_code)]` 掩盖的假入口 |
| Q2 代码质量 | 0.20 | 无 panic/unwrap 滥用；错误类型统一；注释解释"为什么"而非复述代码 |
| Q3 UI 完成度 | 0.30 | 新增入口真有控件、真调命令、真显示结果；沿用既有暖褐配色与排版体系；无死按钮 |
| Q4 文档与实现一致 | 0.15 | 文档声明与源码一致；不吹未实现项 |
| Q5 可读输出与日志 | 0.10 | 构建/测试日志可复现（含环境变量），错误可定位 |

## 强制降级规则

- 任何"按钮存在但命令不存在/命令存在但无人调用/写死状态/TODO 占位"→ correctness 对应子项直接 0 分，并计入 `blocking_issues`。
- 测试或构建日志早于最后一次源码修改 → R3 判 0 并 blocking。
- 声称 NAI/TTS 通过但无真实错误或成功证据 → R5 判 0 并 blocking。
- 文档声称完成而源码没有 → Q4 判 0。
- 自评、无证据断言、"应该可以"一律视为证据缺失。

## Judge 输出（严格 JSON，只输出这一个对象）

```json
{
  "round": "B",
  "total": 0.00,
  "correctness": 0.00,
  "robustness": 0.00,
  "quality": 0.00,
  "subscores": {
    "C1": 0, "C2": 0, "C3": 0, "C4": 0, "C5": 0, "C6": 0, "C7": 0, "C8": 0,
    "R1": 0, "R2": 0, "R3": 0, "R4": 0, "R5": 0,
    "Q1": 0, "Q2": 0, "Q3": 0, "Q4": 0, "Q5": 0
  },
  "evidence": [ { "claim": "…", "where": "file:line 或 日志路径:行" } ],
  "blocking_issues": [ "…（每条必须可执行、指向具体文件/验收项）" ],
  "verdict": "ship | reject",
  "notes": "…"
}
```
