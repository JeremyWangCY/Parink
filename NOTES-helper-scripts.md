# 酒馆助手脚本层

卡内位置：`data.extensions.tavern_helper = { scripts: [...], variables: {} }`，每个脚本 `{type:"script", enabled, name, id, info, content, button:{enabled, buttons:[{name, visible}]}, data}`。

## 现在的做法

每个对话一个透明的全屏 WebView（`ui/chat/ScriptOverlay.kt`），加在 Activity 的 `android.R.id.content` 上、盖在 Compose 之上，从顶栏下沿铺到导航栏上沿。卡里的脚本只在这里跑一份；楼层里的卡片 HTML（CardFrame）不再带脚本。

- 页面：`CardFrames.document("", data, 运行时, scripts, layer)`。头部是数据和 lodash / jQuery / helper.js；body 开头是 `assets/frame/scripts.js`（骨架和桥），然后每个脚本前一句 `__gorpScriptBegin(名字, 按钮)`，再跑脚本本身。
- 脚本改写（`chat/ScriptLayer.kt`）：行首 `import x from '…'` / `import {a as b} from` / `import * as` / `import '…'` 改成 `await import(…)`，`export` / `export default` 去掉，整段包成 async IIFE，开头 `await window.__gorpDeps`。多行 import 不认。
- 跳过只引 MagVarUpdate bundle 的脚本（GoRP 原生结算，JS 侧 `Mvu` 由 helper.js 给）。
- 依赖：脚本里有 `z.object` 这类写法或 `registerMvuSchema` 时拉 zod@4.1.12（jsdelivr +esm），`window.z` 是整个模块命名空间（mvu_zod.js 用 `z.z.ZodObject`）。
- 骨架：`#sheld > #chat > #gorp-messages > .mes[mesid]`、`#form_sheld`。骨架本身 `pointer-events:none`，挂进去的子元素默认可点。
- 触摸：scripts.js 把可点元素的矩形（CSS 像素，含开放的 shadow root、挂在 `<html>` 下的元素）报给宿主，DOM 变化 / 滚动 / 每 1.5 秒重算。`ScriptLayerView.dispatchTouchEvent` 按下点不在矩形里就返回 false，FrameLayout 交给下面的 Compose。
- 按钮：`getButtonEvent(名) = 名`，`getScriptButtons` / `replaceScriptButtons` / `appendInexistentScriptButtons` 按「当前脚本」算（只在脚本同步部分准确）。宿主把按钮画在输入框上方，点了 `__gorpButton` 发出以按钮名为名的事件。
- 事件：生成开始 `generation_started`；一轮结束 `message_received`、`character_message_rendered`、`generation_ended`（带最后一楼序号）。数据变了推 `__gorpUpdate`（helper.js 发 `VARIABLE_UPDATE_ENDED`、`MESSAGE_UPDATED`）；执行宿主命令前先推最新数据。

## 龙族卡实测（模拟器）

- ZOD：注册成功。
- 龙族状态栏：挂在顶部，「还没有变量」。开一轮后会不会亮还没验证（要跑一轮）。
- 诺玛小手机（5.3MB）：悬浮眼能点开、能关，界面在 shadow DOM 里。
- 创意工坊：按钮能触发，脚本提示缺接口：getCurrentCharacterId、getCurrentCharacterName、getTavernRegexes、updateTavernRegexesWith、getScriptTrees、updateScriptTreesWith、getCharacter、replaceCharacter、SillyTavern.loadWorldInfo 等。它是往卡里装条目 / 正则 / 脚本的工坊，要做就得给这些接口接上 GoRP 的卡存储。

## 没做

- `.mes` 容器和聊天列表里的真实楼层位置不对应：按楼层挂到消息里的界面只会叠在层上，不跟着列表滚。
- `toastr` 只打日志，界面上看不到。
- 创世回廊 6.0 卡（jsdelivr 远程脚本）没试。
- `mag_variable_initialized`、`mag_command_parsed_for_zod` 这些 MVU 事件不发，ZOD 的校验不会跑。


## 实现（2026-11-02）

### 跑在哪里
酒馆里脚本跑在卡片消息 iframe 里；GoRP 里没有 iframe，改成**每个对话一个透明的全屏 WebView**（`ui/chat/ScriptOverlay.kt`），加在 Activity 的内容层、盖在 Compose 之上。卡片消息自己的 HTML 页面仍然各自独立（`CardFrame`），脚本层只跑脚本。

### ES module
酒馆助手脚本用 `import ... from 'https://cdn...'`（module 顶层 import）。WebView 的普通 `<script>` 不认，改为 `chat/ScriptLayer.kt` 做的转换：
- 行首 `import x from 'u'` → `var x = (await import('u')).default;`
- 具名/`as`/`* as`/纯副作用 import → 对应解构或 `await import('u');`
- 行首 `export` 去掉
- 整段包进 `(async function(){'use strict'; await window.__gorpDeps; ... })()`
脚本之间靠 window 全局协作；`window.__gorpDeps` 是脚本层准备好的依赖（目前是 zod）。

mvu 那条只 import MVU 官方 bundle 的加载脚本会被跳过（`ScriptLayer.parse` 里按 `MVU_BUNDLE` + 长度判断）：GoRP 原生结算变量，JS 侧的 `Mvu` 由 `helper.js` 提供。

### 宿主页面骨架（`assets/frame/scripts.js`）
脚本按酒馆的 DOM 找挂载点，所以页面里造成了替身：
- `#sheld` / `#chat` / `#gorp-messages.mes_list` / `#form_sheld`，每楼一个 `.mes`（带 `data-message-id`）
- 整层 `pointer-events: none`，脚本自己挂的元素自己开 `pointer-events` 才可点
- 状态栏这类把界面直接 `append` 到 `document.body` 的也能跑

### 触摸放行
脚本层盖在全屏上，不能挡住下面的聊天界面：
1. 页面扫描 `documentElement`（含开放的 shadow root）下所有可见、`pointer-events != none`、尺寸 ≥4px 的元素，把矩形（CSS 像素）报给宿主；
2. `ScriptLayerView.dispatchTouchEvent` 只在 `ACTION_DOWN` 时判断：命中任一矩形才继续，否则返回 false，FrameLayout 把事件派给下面的 Compose。
实测：状态栏、小手机、脚本按钮都能点，聊天列表照常滑。

### 其他接口补齐
- `window.__gorpButton(script, name)`：宿主点了脚本按钮 → 以按钮名和 `script_button_clicked` 两个事件名发出，带 `{button, script}` 参数（创意工坊要参数对象）。
- `#send_textarea` / `#send_but` 替身：`getElementById`、`querySelector('#…')` 都返回替身，支持 `.value`、`click()`、`dispatchEvent`、`getBoundingClientRect`，点击时把文字交给宿主发送。小手机发消息靠这个。

### 验证（2026-11-02 龙族卡，模拟器）
- 5 个脚本合计 5.6MB（小手机一个 5.3MB），全部加载运行。
- ZOD 从 jsdelivr 拉 mvu_zod.js，logcat 有「变量结构注册成功」。
- **龙族状态栏**：顶栏（Tom / 阶位 / HP 条 / 负荷条 / 1 0 0 / 芬兰 / 诺 / 展开箭头）正常显示，点开是完整面板（第二幕 黄金瞳、本人/战力/在场/人物志/剧情/行囊/设置 七页），数据从 MVU 变量读出来。
- **龙族小手机**：珍珠龙眼悬浮入口点开，龙族终端界面完整（NORMA 状态、日期 2009年09月03日、当前幕、12 个应用、底部 5 个导航）。
- **创意工坊**按钮出现在输入框上方。

### 已知问题
- 脚本层的视口是 412×778 CSS、dpr 2.625，WebView 屏幕位置 y≈296；触摸换算按 `resources.displayMetrics.density`（2.625）走，实测吻合。
- 创意工坊的实际点击还没验证到底（依赖网络 `https://cygf.gcecilia.cn`）。
- 脚本按钮的点击目前只把事件发到脚本层；如果按钮对应的是酒馆的「设置」面板这类原生 UI，还需要补。
- 状态栏顶部压住了聊天页的顶栏下方一点点，布局上还可以再让一让。
