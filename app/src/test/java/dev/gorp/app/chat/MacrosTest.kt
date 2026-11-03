package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class MacrosTest {
    private fun macros() = Macros("小明", "艾拉", random = Random(1))

    @Test fun namesAndLegacyTags() {
        assertEquals("小明 对 艾拉 说，小明", macros().render("{{user}} 对 {{char}} 说，{{User}}"))
        assertEquals("小明见到艾拉", macros().render("<user>见到<BOT>"))
        assertEquals("你好", Macros("", "艾拉").render("{{user}}好"))
    }

    @Test fun commentsAndUnknownMacros() {
        assertEquals("前后", macros().render("前{{// 作者备注}}后"))
        assertEquals("{{lastMessage}}", macros().render("{{lastMessage}}"))
    }

    @Test fun variables() {
        val m = macros()
        assertEquals("", m.render("{{setvar::好感::3}}{{addvar::好感::2}}"))
        assertEquals("5", m.render("{{getvar::好感}}"))
        assertEquals("6", m.render("{{incvar::好感}}"))
        assertEquals("true|false", m.render("{{hasvar::好感}}|{{hasvar::无}}"))
        m.render("{{setglobalvar::世界::{{char}}的世界}}")
        assertEquals("艾拉的世界", m.global["世界"])
    }

    @Test fun ifElseNestedAndShorthand() {
        val m = macros()
        m.local["醒着"] = "true"
        m.local["夜晚"] = "0"
        val text = "{{if .醒着}}\n醒{{if .夜晚}}夜{{else}}昼{{/if}}\n{{else}}睡{{/if}}"
        assertEquals("醒昼", m.render(text))
        assertEquals("不在", m.render("{{if !.醒着}}在{{else}}不在{{/if}}"))
        assertEquals("有名字", m.render("{{if {{char}}}}有名字{{/if}}"))
        assertEquals("b", m.render("{{if::0::a::b}}"))
    }

    @Test fun trimAndNewline() {
        assertEquals("甲\n乙丙", macros().render("甲{{newline}}乙  \n{{trim}}\n 丙"))
    }

    @Test fun escapedMacroResolvesOnLaterPass() {
        val m = macros()
        m.local["名"] = "{{char}}"
        assertEquals("艾拉", m.render("{{getvar::名}}"))
    }
}
