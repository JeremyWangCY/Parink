package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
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

    @Test fun parsesEnabledScriptsAndButtons() {
        val scripts = ScriptLayer.parse(card)
        assertEquals(listOf("启用脚本"), scripts.map { it.name })
        assertEquals(listOf("重新处理变量"), scripts.single().buttons)
        assertTrue(scripts.single().code.contains("window.ok=true"))
        assertEquals(listOf("启用脚本", "停用脚本"), ScriptLayer.parse(card, includeDisabled = true).map { it.name })
    }
}
