# Android Release 签名：keystore 保管、CI 签名与恢复

本文只讲 release 签名的密钥材料与 CI 链路。构建、签名、校验、上传这一整套打包流程都在 [`.github/workflows/android.yml`](../.github/workflows/android.yml) 里（`workflow_dispatch` 或 `v*` tag 触发）；第 3 节逐条解释该 workflow 中与签名有关的环节。

## 1. 为什么这把 key 比代码重要

`dev.parink.app` 是全新包名，签名可以从头选，没有历史包袱。但**一旦用这把 key 发布过任何一版，它就永久不能更换**：

- 同一包名的后续 APK 必须由同一把 key（同一套证书）签名，Android 才允许升级安装。
- key 丢失或更换的后果不是"重新出一版安装包"，而是**所有已安装用户永远无法升级**，只能卸载重装，本地数据全部丢失（应用内数据、插件配置、钥匙串里的密钥都要重新来一遍）。
- 因此密钥材料的保管重要性比代码高一个量级：代码丢了能从 GitHub 找回，key 丢了找不回来。

## 2. 材料清单与当前位置

| 材料 | 说明 | 是否入库 |
|---|---|---|
| `parink-release.jks` | PKCS12 keystore，RSA 4096，10000 天有效期，alias `parink` | **禁止** |
| `keystore.properties` | store 口令 / key 口令 / alias（本地构建与人工签名用） | **禁止** |
| GitHub Secrets（三个） | `ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_PASSWORD` | 只存密文值，写入后不可读回 |

仓库内对应的 `.gitignore` 规则：`*.jks`、`*.keystore`、`*.p12`、`keystore.properties`、`/dist/`。keystore 与本机口令文件的落地目录**必须在任何 git 仓库或 worktree 之外，也不能放在任何云同步盘里**（建议放在家目录下的独立密钥目录，如 `~/Keys/<项目>/`，并在 `.gitignore` 之外再单独确认 `git check-ignore` 生效）。

GitHub Secrets **只能写入、不能读回**（`gh secret list` 只看得到名字和时间）。只存那里等于没有第二份——仓库被删、owner 账号丢失、Secrets 被覆盖，都等于 key 消失。所以必须另有离线副本，见第 4 节。

## 3. CI 签名链路（`.github/workflows/android.yml`）

1. **`Check release signing secrets`**：三个 secret 任一为空即 `::error::` + 退出 1，并在 job summary 写清缺哪个、去哪个页面补。绝不退回 debug keystore，也不 `continue-on-error`。三个 secret **只在 step 级 `env:` 下**注入真正读取它们的三步（`Check release signing secrets` / `Import release keystore into runner temp` / `Sign release APK with release keystore`），job 级 `env:` 里没有任何密钥——否则按 tag 而不是按 SHA 固定的第三方 action（`checkout` / `setup-java` / `setup-android` / `upload-artifact` / `rust-toolchain`）也会拿到 keystore 与口令。alias 不走 secret，是 workflow 里的普通变量 `ANDROID_KEY_ALIAS: parink`（alias 名不是敏感信息，放 secret 会让 GitHub 把日志里所有 `parink` 打码成 `***`，产物名反而看不清）。
2. **`Import release keystore into runner temp`**：base64 解码到 `$RUNNER_TEMP/parink-release.jks`，`chmod 600`；先用 `keytool -list -storepass:env` 验证口令与别名能读通，避免打包 20 分钟后才在签名步骤失败。
3. **`Initialize & build Tauri Android APK`**：沿用原有 `tauri android build --apk`，产物是未签名的 APK。
4. **`Sign release APK with release keystore`**：`apksigner sign --ks "$KEYSTORE_FILE" --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD --out dist/android/parink-android-<version>-aarch64.apk`。`KEYSTORE_FILE` 由上一步写进 `$GITHUB_ENV`，值是 keystore 的**文件全路径**（不是目录）。口令只以 `env:变量名` 形式出现在命令行，`echo` / `set -x` 都不会把值写进日志（GitHub 侧也会对 secret 值打码）。
5. **`Verify signed APK signature`**：`apksigner verify --print-certs --verbose`，非 0 即失败；额外断言签发者是 `CN=Parink`（出现 `CN=Android Debug` 直接判失败）、产物名不含 `unsigned`、签名后 `aapt2 dump badging` 的 `application-label` 与 `versionName` 仍正确；证书 SHA-256 写进 job summary。
6. **`Upload signed Android APK artifact`**：只上传 `dist/android/*.apk`（签名后成品）。
7. **`Remove keystore from runner temp`**：`if: always()` 删除 runner 上的临时 keystore。

`workflow_dispatch` 与 `v*` tag 触发，没有 `pull_request` 触发，所以 fork PR 不会走到"拿不到 secret"的路径；如果真的在缺 secret 的环境里跑，失败信息就是第 1 步那一段人话。

## 4. 备份与恢复

最低要求（缺一不可）：

1. **离线介质**：`parink-release.jks` + `keystore.properties` 加密后放进密码管理器附件，另存一份到不联网的 U 盘 / 移动硬盘，两者放在不同物理位置。
2. **口令单独记**：口令写进密码管理器条目（与 keystore 文件分开记录），并留一份纸质副本。口令丢了 keystore 就打不开，等于没有。
3. **不要放进**：云同步目录（OneDrive / iCloud / 坚果云 / 百度网盘）、聊天软件、邮箱草稿、公开或私有 git 仓库、CI 日志、issue / PR 正文。
4. **每半年检一次**：从备份中取出 keystore，`keytool -list -v -keystore parink-release.jks` + `apksigner verify --print-certs` 核对证书 SHA-256 与本文档记录一致。

已记录的证书信息（可公开，用于核对，不含口令）：

```
subject  : CN=Parink, OU=Parink, O=Parink, L=., ST=., C=CN
issuer   : CN=Parink, OU=Parink, O=Parink, L=., ST=., C=CN（自签名）
算法     : SHA384withRSA / RSA 4096
有效期   : 2026-11-30 → 2054-04-17（10000 天）
SHA-1    : E7:6A:8D:21:8D:74:BE:A7:A8:2D:D6:CA:D0:AD:E0:49:7C:2D:1D:E7
SHA-256  : 4B:23:AD:5E:44:0C:E1:AA:5F:65:9C:CF:36:14:78:86:24:7A:2D:E0:76:F4:8D:F6:DB:7A:64:56:02:F7:DB:5C
```

恢复步骤（换机器 / CI 重建）：

```bash
# 1. 从备份取回 parink-release.jks 与口令，放到仓库外的目录
# 2. 重建 GitHub Secrets（口令从密码管理器取，不要贴进 shell 历史）
gh secret set ANDROID_KEYSTORE_BASE64 --repo JeremyWangCY/Parink --body "$(base64 -w0 /path/to/parink-release.jks)"
gh secret set ANDROID_KEYSTORE_PASSWORD --repo JeremyWangCY/Parink
gh secret set ANDROID_KEY_PASSWORD --repo JeremyWangCY/Parink
gh secret list --repo JeremyWangCY/Parink        # 只核对三个名字
# 3. 本地核对指纹
apksigner verify --print-certs parink-android-<version>-aarch64.apk
```

删除本地生成的 base64 临时文件；`gh secret set` 走 stdin/`--body` 后不要留在 shell history 或临时目录里。

## 5. 以后迁移到 Play App Signing

Google Play 的 App Signing 模式下，开发者只持有 **upload key**，Google 持有真正的 app signing key：

1. 首次上架时在 Play Console 选择"让 Google 管理应用签名密钥"，上传现有 release APK 的签名公钥（或直接上传现成签名 APK 由 Play 接管）。
2. 之后 CI 打出来的 APK/AAB 只需用 upload key 签名（当前这把 key 继续用），Play 校验通过后用 app signing key 重新签名分发给用户。
3. 好处：upload key 泄露或丢失可以**申请重置**（Play Console → 应用完整性 → 申请重置上传密钥），不会伤害已安装用户的升级链路；真正的 app signing key 由 Google 保管，不会因本地丢失而不可恢复。
4. 注意：迁移到 Play App Signing 之后，从这个仓库 CI 直接下载安装的 APK 与 Play 分发的 APK 签名不一致，二者不能互相覆盖升级。想保留侧载渠道，就继续用这把 release key 直签；两条渠道的包名/升级链路要分开考虑。

无论是否迁移 Play App Signing，第 4 节的离线备份都要做——upload key 重置虽然可行，但要和 Google 走审核流程，不是应急手段。

## 6. 本地人工签名（CI 之外）

```bash
# 在仓库根目录，APK 为未签名产物；keystore 放在仓库与云同步盘之外
# KEYSTORE_FILE 是 keystore 的**文件全路径**（含文件名，不是目录），与 CI 里的同名变量同义
KEYSTORE_FILE="$HOME/Keys/parink/parink-release.jks"

# 口令走交互式输入（不回显、不进 shell 历史），不要写成 export ...='明文'
read -rsp 'store password: ' ANDROID_KEYSTORE_PASSWORD; echo
read -rsp 'key password:   ' ANDROID_KEY_PASSWORD; echo
export ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_PASSWORD

apksigner sign \
  --ks "$KEYSTORE_FILE" \
  --ks-key-alias parink \
  --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
  --key-pass env:ANDROID_KEY_PASSWORD \
  --out dist/android/parink-android-<version>-aarch64.apk \
  <tauri 产出的未签名 apk>
apksigner verify --print-certs dist/android/parink-android-<version>-aarch64.apk
```

指纹必须与 CI 产物、与第 4 节记录的 SHA-256 完全一致；不一致说明用错了 keystore。
