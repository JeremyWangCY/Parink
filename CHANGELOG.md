# 变更记录

索引式记录：每条一行，安装包校验值、签名指纹与已知事项留在对应的 GitHub Release。版本号以仓库 `0.3.5` 为准。

## [Unreleased]

### Added

- 本机 web 桥：桌面进程内起 `127.0.0.1` HTTP/SSE 服务，浏览器里用真实数据调试（`docs/web-bridge.md`）
- 系统托盘：关窗缩到托盘，双击开桌面窗口，右键「在浏览器打开」
- 导出选项块：每层候选行动逐条成行，带检定的标出属性与难度，选择行与检定行分开；由单个「保留选项与判定」开关控制
- 十楼实测用例：写入 `usage_log` / `runtime_logs` / `dice`，复盘与界面看到的一致

### Changed

- 导出切章改为按纪要行绑定的楼层区间切分（第 i 章 = 上一行到本行覆盖的楼层），不再按数量平均铺
- 纪要表按自己的周期字段更新（默认每 5 层一次），不再每层都写一行
- 填表阶段返回真实 token 用量，`update` 阶段不再恒为 0

### Fixed

- 导出书章节标题与正文错位一个回合；纪要行少于楼层时首章无标题
- 检定行出现「检定：（检定：…）」双前缀
- 老库默认记录表模板缺周期字段，导致所有表按每层填充
- 非回环地址且未设置 `PARINK_WEB_TOKEN` 时 web 桥拒绝启动，避免把库与文件操作暴露到局域网

## [0.3.5] — 2026-12-01

### Changed

- 品牌与标识收口：包名、crate 名、密钥串常量、插件命名空间统一为 `parink`；应用标识改为 `dev.parink.app`
- 桌面端首次启动自动迁移数据目录与钥匙串：staging 拷贝 → 校验 → 原子落位，旧目录只读保留可回滚
- Android 换包名后是全新应用，升级需先导出备份再导入（`docs/identifier-migration.md`）

### Added

- Android 正式签名：CI 用 release keystore 产出 v2 + v3 签名 APK；缺 secret 时明确失败，不回落 debug 签名

### Fixed

- Android workflow 此前从未真正跑起来：`setup-android` 的 `tools` 包、空的 Rust toolchain 输入、缺 `@types/node` 全部修正

### Known issues

- Android 未做真机升级实测；桌面端迁移只在 Windows 上验证

## [0.3.4] — 2026-11-30

### Fixed

- 生成链路取消令牌 TOCTOU 并发窗口（改用 RAII 守卫），构思结果正确传入评审阶段，阶段 token 用量记准
- 插件预算表内存累积与并发覆盖；`RollDice` 多轮工具调用缓存；世界书单汉字边界正则静默失效
- 前端数字步进器聚焦期无法分步键入、检查器异步竞态与消息渲染记忆化失效

### Changed

- 复用进程级 `reqwest::Client`、热路径正则改 `OnceLock`、运行日志每 50 条批量修剪；升级 `reqwest 0.13`
- 设置中心、工作台、角色卡工作室改为懒加载拆包（主包约 −25%）；接入 Biome 与 `ts-rs` DTO 契约校验

### Known issues

- 本版只有 Windows x64 安装包，Android APK 未随版发出

## [0.3.1] — 2026-11-27

### Fixed

- Android 备份导入：经系统文件选择器读 ZIP，用应用私有缓存解包，旧的全选 ZIP 可直接导入
- Android 与 Windows 启动图标统一

## [0.2.0] — 2026-11-26

### Added

- 品牌改为 Parink，Windows（NSIS）与 Android（arm64 APK）双端统一发布，本地数据目录与跨端 `.zip` 备份保持兼容
- 独立四合一工作台：角色卡 / 预设 / 世界书 / 记录表的无损改造，带固定验收项与生效卡试跑
- 全局运行日志与诊断中心：SQLite 持久化 + 实时推送、分模块采集开关、密钥脱敏、Trace 瀑布耗时与报错归因
- 自动检查更新：SemVer 比对、启动静默检查、按平台直链下载

### Changed

- 阅读与交互：HTML 状态栏缓存保活、30 楼轻分页与顶滚补载、设置批量防抖落盘、移动端 swipe 防误触
- 纯小说 EPUB/TXT 导出升级：按纪要智能合章、清理协议与剧本标签、弯引号排版与封面嵌入
