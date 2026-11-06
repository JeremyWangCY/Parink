package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 酒馆助手脚本（extensions.tavern_helper.scripts）的执行方式。
 * 酒馆里脚本跑在 iframe 里、用 ES module 的 import 拉远程依赖；WebView 里没有 iframe，
 * 所以这里把每个脚本分成「import 部分」和「主体」：import 改写成 await import(...)，主体原样执行，
 * 整段包在 async 函数里（模块顶层 await 和 await import 都能用）。
 * 脚本层的骨架和桥在 assets/frame/scripts.js，[CardFrames.document] 把它和这些脚本拼成脚本层页面。
 */
object ScriptLayer {
    /** 一个可执行的脚本：[name] 是卡里的脚本名，[code] 是包好的 async 函数体。 */
    data class Script(val name: String, val code: String, val buttons: List<String>)

    /** 卡里的脚本清单：[includeDisabled] 为 false 时跳过停用的。只引入 MVU 本体的脚本跳过：GoRP 原生结算变量，JS 侧的 Mvu 由 helper.js 提供。 */
    fun parse(card: dev.gorp.app.data.card.CharacterCard, includeDisabled: Boolean = false): List<Script> {
        val raw = (card.extensions["tavern_helper"] as? JsonObject)?.get("scripts") as? JsonArray ?: return emptyList()
        return raw.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val name = obj.str("name") ?: return@mapNotNull null
            val enabled = (obj["enabled"] as? JsonPrimitive)?.booleanOrNull != false
            if (!includeDisabled && !enabled) return@mapNotNull null
            val content = obj.str("content") ?: return@mapNotNull null
            if (MVU_BUNDLE.containsMatchIn(content) && content.length < MVU_LOADER) return@mapNotNull null
            Script(name, transform(content), buttons(obj))
        }
    }

    /** 脚本带的名字列表（按钮）。 */
    private fun buttons(obj: JsonObject): List<String> {
        val button = obj["button"] as? JsonObject ?: return emptyList()
        if ((button["enabled"] as? JsonPrimitive)?.booleanOrNull == false) return emptyList()
        return (button["buttons"] as? JsonArray).orEmpty().mapNotNull { item ->
            val entry = item as? JsonObject ?: return@mapNotNull null
            if ((entry["visible"] as? JsonPrimitive)?.booleanOrNull == false) return@mapNotNull null
            entry.str("name")?.takeIf(String::isNotBlank)
        }
    }

    /**
     * ES module 转成可执行的函数体：
     * - 行首的 import 改成 await import(...)（静态 import 不能出现在函数体里）；
     * - 行首的 export 去掉（没有模块之间的导出关系，脚本之间的协作靠 window 全局）。
     * 整段包成 `(async function(){ ... })()`，顶层 await 在 async 函数里合法；开头先等脚本层的依赖（zod）。
     */
    fun transform(source: String): String {
        val body = StringBuilder()
        for (line in source.split('\n')) {
            val trimmed = line.trimStart()
            when {
                IMPORT.matches(trimmed) -> body.append(importLine(trimmed.trimEnd())).append('\n')
                SIDE_EFFECT.matches(trimmed) -> body.append("await import(").append(SIDE_EFFECT.find(trimmed)!!.groupValues[1]).append(");\n")
                EXPORT.containsMatchIn(trimmed) -> body.append(EXPORT.replaceFirst(trimmed, "").trimStart()).append('\n')
                else -> body.append(line).append('\n')
            }
        }
        return "(async function(){'use strict';\nawait window.__gorpDeps;\n" + body + "\n})();"
    }

    /** 一条 import 改写成 await import：有默认导入就取 default，有具名导入就解构，纯副作用直接 await。 */
    internal fun importLine(line: String): String {
        val match = IMPORT.find(line) ?: return line
        val clause = match.groupValues[1].trim()
        val target = match.groupValues[2]
        // MVU 的 zod 工具（registerMvuSchema）由脚本层本地提供，不从网上拉。
        if (MVU_ZOD.containsMatchIn(target)) return "var " + clause.replace(" as ", ": ") + " = window.__gorpMvuZod;"
        return when {
            // 纯副作用：await 一下就行，不取返回值。
            clause.isEmpty() -> "await import($target);"
            // 具名导入：解构出来，as 换成 JS 的冒号。
            clause.startsWith("{") -> "var " + clause.replace(" as ", ": ") + " = (await import($target));"
            // 命名空间导入。
            clause.startsWith("* as ") -> "var " + clause.removePrefix("* as ").trim() + " = (await import($target));"
            // 默认导入。
            else -> "var " + clause + " = (await import($target)).default;"
        }
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private val IMPORT = Regex("""^import\s+([\s\S]*?)\s+from\s+(['"][^'"]+['"])\s*;?\s*$""")
    private val SIDE_EFFECT = Regex("""^import\s*(['"][^'"]+['"])\s*;?\s*$""")
    /** 脚本用到全局 zod。 */
    val ZOD = Regex("""\bz\.(?:object|string|number|boolean|array|enum|union|literal|record|coerce|preprocess)\b|registerMvuSchema""")
    /** MVU 本体：jsdelivr 的写法带不带 @版本 都有（MagVarUpdate@beta/… 和 MagVarUpdate/…）。 */
    private val MVU_BUNDLE = Regex("""MagVarUpdate(?:@[^/'"]*)?/artifact/bundle\.js""")
    /** StageDog 的 mvu_zod 工具模块，只导出 registerMvuSchema。 */
    private val MVU_ZOD = Regex("""/mvu_zod\.js['"]$""")
    /** 只有一两行 import 的才算 MVU 加载脚本，混了别的逻辑的照常跑。 */
    private const val MVU_LOADER = 400
    private val EXPORT = Regex("""^export\s+(?:default\s+)?""")
}
