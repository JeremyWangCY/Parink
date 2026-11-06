package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 酒馆助手脚本转成可执行函数体：静态 import 要变 await import，export 要去掉，整段包成 async 函数。 */
class ScriptLayerTest {
    @Test fun wrapsInAsyncFunction() {
        val code = ScriptLayer.transform("console.log('hi')")
        assertTrue(code.startsWith("(async function(){'use strict';"))
        assertTrue(code.trimEnd().endsWith("})();"))
        assertTrue(code.contains("console.log('hi')"))
    }

    @Test fun rewritesSideEffectImport() {
        val code = ScriptLayer.transform("import 'https://cdn.example/bundle.js'")
        assertTrue(code.contains("await import('https://cdn.example/bundle.js');"))
        assertFalse(code.contains("import 'https://cdn.example/bundle.js'\n"))
    }

    @Test fun rewritesNamedImport() {
        val code = ScriptLayer.transform("import { registerMvuSchema } from 'https://cdn.example/zod.js';")
        assertTrue(code.contains("var { registerMvuSchema } = (await import('https://cdn.example/zod.js'));"))
    }

    @Test fun rewritesAliasedImport() {
        val code = ScriptLayer.transform("import { foo as bar } from 'https://cdn.example/x.js';")
        // 具名导入的 as 换成解构的冒号（foo: bar 是合法的 JS 写法），保持可执行。
        assertTrue(code, code.contains("var { foo: bar }"))
    }

    @Test fun stripsExport() {
        val code = ScriptLayer.transform("export const Schema = z.object({})")
        assertTrue(code.contains("const Schema = z.object({})"))
        assertFalse(code.contains("export const"))
    }

    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"测试","extensions":{"tavern_helper":{"scripts":[
              {"type":"script","enabled":true,"name":"启用脚本","content":"window.ok=true","button":{"enabled":true,"buttons":[{"name":"重新处理变量","visible":true},{"name":"隐藏按钮","visible":false}]}},
              {"type":"script","enabled":false,"name":"停用脚本","content":"window.no=true"}
            ]}}}}""",
        ).jsonObject,
    )

    /** 只引入 MVU 本体的加载脚本跳过（GoRP 原生结算变量）：带 @版本 和不带的两种 jsdelivr 写法都要认。 */
    @Test fun skipsMvuLoaderWithOrWithoutVersion() {
        fun scriptCard(vararg contents: String) = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"测试","extensions":{"tavern_helper":{"scripts":[""" +
                    contents.mapIndexed { i, c -> """{"type":"script","enabled":true,"name":"s$i","content":${Json.encodeToString(String.serializer(), c)}}""" }
                        .joinToString(",") + "]}}}}",
            ).jsonObject,
        )
        val card = scriptCard(
            "import 'https://testingcf.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate/artifact/bundle.js';",
            "import 'https://testingcf.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate@beta/artifact/bundle.js';",
            "window.keep = true",
        )
        assertEquals(listOf("s2"), ScriptLayer.parse(card).map { it.name })
    }

    /** mvu_zod 工具由脚本层本地提供：import 改成取 window.__gorpMvuZod，不再 await import 远程地址。 */
    @Test fun mvuZodImportIsLocal() {
        val code = ScriptLayer.transform("import { registerMvuSchema } from 'https://testingcf.jsdelivr.net/gh/StageDog/tavern_resource/dist/util/mvu_zod.js';")
        assertTrue(code, code.contains("var { registerMvuSchema } = window.__gorpMvuZod;"))
        assertFalse(code, code.contains("mvu_zod.js"))
    }

    @Test fun parsesEnabledScriptsAndButtons() {
        val scripts = ScriptLayer.parse(card)
        assertEquals(listOf("启用脚本"), scripts.map { it.name })
        assertEquals(listOf("重新处理变量"), scripts.single().buttons)
        assertTrue(scripts.single().code.contains("window.ok=true"))
        assertEquals(listOf("启用脚本", "停用脚本"), ScriptLayer.parse(card, includeDisabled = true).map { it.name })
    }
}
