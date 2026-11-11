# NovelAI 出图超时：定位与模拟器实测（2026-11-11，gorp35）

只在测试卡「怪谈社」上操作；用的是用户自己填好的 NovelAI 配置（地址 https://image.novelai.net、模型 nai-diffusion-4-5-full），
全程没有读取、截图或复述 Key。

## 现象
插图一直失败，界面只显示「这张没画成：等太久没有回应：网络慢，或服务方在排队」（before-fix-timeout.png）。

## 原因
1. **GoRP 侧（已修）**：`ImageClient` 只设了整体 `callTimeout(3 分钟)`，读超时是 OkHttp 默认的 10 秒。
   NovelAI 官方出图本来就要几十秒（用户手机上 st-chatu8 的日志：10.8 秒、39.7 秒、49.3 秒），10 秒必然掐断。
   另外 `naiAttempt` 里读响应体在 try 外面，读超时直接冒到界面，不回退、也不列出试过的地址。
2. **测试环境**：这台电脑直连不到 image.novelai.net（TCP 超时），需走本机代理 127.0.0.1:7890。
   用户手机能直接出图，是网络环境不同，与 GoRP 无关。
3. 之前怀疑的「镜像站兼容」与这次无关：st-chatu8 日志显示它用的是「站点：官网」直连，云端队列只是排队锁。

## 修复
分支 `claude/fix-nai-body-timeout`，commit ed87223（基于 integrate 2eaac68），CI run 42974944526 绿。
- NovelAI 请求单独把读超时放宽到 3 分钟（其他后端不变）。
- 读响应体出错按「换下一个地址」处理；全部失败时报错列出试过的地址。
- `NovelAiMirrorTest` 补两条：首个地址读超时回退到第二个；全部超时时列出试过的地址。

## 模拟器实测
| 次 | 包 | 网络 | 结果 | 截图 |
|---|---|---|---|---|
| 1、2 | 2eaac68（未修） | 直连（连不上官方域名） | 约 90 秒后「等太久没有回应」 | before-fix-timeout.png |
| 3 | ed87223（已修） | 模拟器 `-http-proxy` + 系统代理两层 | 几秒内「安全连接失败」：两层代理把 TLS 弄坏（系统 DownloadManager 同样报 BAD_DECRYPT），环境问题 | double-proxy-ssl-error.png |
| 4 | ed87223（已修） | 只用系统代理 `settings put global http_proxy 10.0.2.2:7890` | **成功**：43 秒时仍在「画图中」，75 秒内出图，图插在对应段落后，可展开显示 | after-fix-drawing-43s.png, after-fix-image-shown.png |

第 4 次耗时超过 43 秒，证明默认 10 秒读超时一定失败、放宽后能等到图。

### integrate 3ea89ec 复测（含 ed87223 + 28aed6e 失败详情 / 等待时间设置）
- CI run 42977183762（success）的 debug 包，签名 SHA-256 2458bade…，`adb install -r` 覆盖。
- 网络对照（不带 Key、不发生成请求）：模拟器直连 image.novelai.net:443 → TCP 失败（rc=1）；
  经电脑代理 `CONNECT image.novelai.net:443`（10.0.2.2:7890）→ `HTTP/1.1 200 Connection established`。
- 长按已有插图 →「重新抽卡」，15:30:49 点下：11 秒时仍在「重新抽卡 · 11 秒」，约 39 秒内出新图，插在对应段落后、正常显示。
  截图：integrate-3ea89ec-drawing-11s.png、integrate-3ea89ec-image-shown.png。只用了这 1 次。

### 为什么没用模拟器的 `-http-proxy` 启动参数
试过：只带 `-http-proxy http://127.0.0.1:7890` 启动时，出图报「安全连接失败」（emulator-http-proxy-flag-ssl-error.png），
同一时段系统 DownloadManager 也报 `SSLProtocolException … BAD_DECRYPT`，说明这个参数的隧道在本机会弄坏 TLS 数据。
改为不带该参数、只设系统代理 `settings put global http_proxy 10.0.2.2:7890` 后两次出图都成功。
这只是模拟器里的网络设置，可随时关掉：`adb shell settings put global http_proxy :0`。电脑的系统设置、代理软件都没动。

## 状态
- 修复分支未合入 integrate。
- 模拟器现在装的是 ed87223 的 debug 包，系统代理 `global http_proxy = 10.0.2.2:7890` 仍开着（关掉：`adb shell settings put global http_proxy :0`）。
- 本地假镜像服务那组（场景 A–I）没有在设备上跑：这次问题与镜像无关，镜像兼容由 `NovelAiMirrorTest` 覆盖。
