# 第三方许可证清单

GoRP 发布包里包含的第三方代码，分两类：Gradle 依赖（编译进 APK）和 `app/src/main/assets` 里的前端脚本。App 内展示用的是同一份内容的纯文本版：`app/src/main/assets/licenses.txt`。

维护规则：在 `app/build.gradle.kts` 里增删 `implementation` 依赖，或者往 `assets` 里加第三方脚本时，同一个提交里要同步改这两个文件。`testImplementation` / `debugImplementation` 不进发布包，不用列。

## Gradle 依赖（`app/build.gradle.kts`）

| 依赖（直接声明的版本） | 带进来的传递依赖 | 许可证 | 版权方 |
|---|---|---|---|
| `androidx.core:core-ktx` 1.15.0 | `androidx.annotation`、`androidx.collection`、`androidx.lifecycle` 等 AndroidX 基础库，`org.jspecify:jspecify` | Apache-2.0 | The Android Open Source Project；jspecify 为 The JSpecify Authors |
| `androidx.activity:activity-compose` 1.9.3 | `androidx.activity`、`androidx.savedstate` | Apache-2.0 | The Android Open Source Project |
| `androidx.lifecycle:lifecycle-runtime-compose` / `lifecycle-viewmodel-compose` 2.8.7 | `androidx.lifecycle` 各模块 | Apache-2.0 | The Android Open Source Project |
| Compose BOM 2024.12.01：`ui`、`material3`、`material-icons-extended`、`ui-tooling-preview` | `androidx.compose.*`（runtime、foundation、animation、material-ripple 等） | Apache-2.0 | The Android Open Source Project |
| `androidx.room:room-runtime` / `room-ktx` 2.6.1 | `androidx.sqlite`、`androidx.arch.core` | Apache-2.0 | The Android Open Source Project |
| `androidx.javascriptengine:javascriptengine` 1.1.1 | — | Apache-2.0 | The Android Open Source Project |
| `androidx.concurrent:concurrent-futures-ktx` 1.3.0 | `com.google.guava:listenablefuture` | Apache-2.0 | The Android Open Source Project；Guava 为 The Guava Authors |
| `androidx.webkit:webkit` 1.12.1 | — | Apache-2.0 | The Android Open Source Project |
| Kotlin 标准库 2.1.0（编译器插件带入） | `org.jetbrains:annotations` | Apache-2.0 | JetBrains s.r.o. and Kotlin Programming Language contributors |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` 1.9.0 | `kotlinx-coroutines-core` | Apache-2.0 | JetBrains s.r.o. and contributors |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` 1.7.3 | `kotlinx-serialization-core` | Apache-2.0 | JetBrains s.r.o. and contributors |
| `com.squareup.okhttp3:okhttp` 4.12.0 | `com.squareup.okio:okio` | Apache-2.0 | Square, Inc. |
| `io.coil-kt:coil-compose` 2.7.0 | `coil-base`、`coil-compose-base` | Apache-2.0 | Coil Contributors |

## 前端脚本（`app/src/main/assets`）

| 文件 | 项目与版本 | 许可证 | 版权方 | 出处说明 |
|---|---|---|---|---|
| `frame/jquery.min.js` | jQuery 3.7.1 | MIT | OpenJS Foundation and other contributors | `frame/NOTICE.txt` |
| `frame/zod.js` | zod 4.1.12 | MIT | Colin McDonnell | 许可证全文 `frame/zod.LICENSE.txt`；来源与 sha256 见 `frame/NOTICE.txt` |
| `template/lodash.min.js` | Lodash 4 | MIT | OpenJS Foundation and other contributors | `template/NOTICE.txt` |
| `template/ejs.js` | EJS 3.1.9 | Apache-2.0 | Matthew Eernisse | `template/NOTICE.txt` |

`frame/helper.js`、`frame/scripts.js`、`frame/acu-dice.js`、`plugin/runtime.js`、`template/runtime.js` 都是 GoRP 自己写的，不在清单里。

## 仓库自身

仓库目前没有 `LICENSE`。GoRP 自身用什么许可证、要不要开源，由项目所有者决定，这份清单不替它选。
