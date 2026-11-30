# 应用标识迁移：`dev.gorp.desktop` → `dev.parink.app`

## 标识一览

| 位置 | 旧值 | 新值 |
|---|---|---|
| `tauri.conf.json` `identifier` | `dev.gorp.desktop` | `dev.parink.app` |
| 桌面端数据目录名（= identifier） | `%APPDATA%\dev.gorp.desktop` | `%APPDATA%\dev.parink.app` |
| Android `namespace` / `applicationId` | `dev.gorp.desktop` | `dev.parink.app` |
| 系统钥匙串 service | `dev.gorp.GoRP` | `dev.parink.app` |

更早的历史标识（仅出现在旧 Kotlin 实现的注释与本文件里，不再被引用）：`dev.gorp.app.chat.*`。

## 桌面端：自动搬家

数据目录名就是 bundle identifier，所以改 identifier 等于换了数据目录。启动时 `lib.rs` 的 `.setup()` 会在 `secrets::init_data_root` 与 `Store::open` 之前调用 `migrate::run(新目录, 旧目录)`，旧目录由「新目录的父目录 + `dev.gorp.desktop`」直接推导。

判定与分支：

| 情况 | 行为 |
|---|---|
| `新目录/migration.json` 存在 | 已完成，直接返回（幂等） |
| 旧目录不存在 | 全新用户，什么都不做 |
| 新目录不存在或为空 | 正常搬迁 |
| 新目录存在但没有业务库（空壳） | 先挪到 `<新目录>.aborted-<时间戳>`，再搬迁 |
| 新目录已有非空 `gorp.db` | 不覆盖任何文件，只补建缺失的子目录并记日志 |

落地步骤：复制到同级的 `.migrating-<pid>` → 校验（文件数 / 总字节数与源一致，且 `gorp.db` 通过 `PRAGMA integrity_check`）→ `rename` 就位 → 原子写入 `migration.json`。

- **旧目录只读不删**：出问题可以直接把 `dev.gorp.desktop` 改名回 `dev.parink.app` 回滚。
- 搬迁失败只记日志、不阻断启动；旧目录仍在，日志里带具体失败原因。

## 钥匙串：单独一段，可续

钥匙串 service 也从 `dev.gorp.GoRP` 换成 `dev.parink.app`。这一段在 `Store` 打开之后执行（要先有数据才列得出 account：模型、服务、联网插件、图像 / 语音服务）：

- 读到旧 service 的条目 → 写进新 service → 立刻在 `keychain-migration.json` 里记一条，中断后可续跑。
- 写新 service 失败只记日志降级：运行时 `secrets::Entry` 会先读新 service，缺失时回退读旧 service 并尝试补写，本次读取照常成功。
- **旧条目一律不删**，保留回滚。

## Android：重装会丢本地数据

包名从 `dev.gorp.desktop` 换成 `dev.parink.app`，Android 会把它当成另一个应用：无法原地升级，旧版本的应用私有数据（SQLite、插图、钥匙串密文）留在旧包名下面，新版本读不到，系统也会在卸载旧版本时一并清除。

升级步骤：在旧版本里先导出备份（`.zip`），安装新包名的版本后导入。不导出就直接换装等于清空本地数据。

## 校验

```bash
cargo test --workspace
cd desktop && npm run check
git grep -n "dev\.gorp"
```

`git grep "dev\.gorp"` 的残留只允许两类：迁移读取旧值的路径（`migrate` 模块、`secrets` 的 `LEGACY_SERVICE`）与文档 / 历史注释里的说明。
