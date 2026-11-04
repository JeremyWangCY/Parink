package dev.gorp.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsTest {
    private val reply = "<think>先想想</think>\n<content>\n雨停了。\n</content>\n<options>\n1. 出门\n2. 留下\n</options>\n<recap>雨停</recap>\n<disclaimer>略</disclaimer>"

    @Test
    fun displayUnwrapsOrHides() {
        assertEquals("雨停了。", Tags.display(reply))
        assertEquals("雨停了。\n\n<status>体力 3</status>".replace("<status>", "").replace("</status>", ""), Tags.display("<content>雨停了。</content>\n\n<status>体力 3</status>"))
        assertEquals("没有标签", Tags.display("没有标签"))
        // 流式输出时没收尾的思维链也不显示。
        assertEquals("", Tags.display("<think>还在想"))
        // 不碰长得像的别的标签。
        assertEquals("<contents>x</contents>", Tags.display("<contents>x</contents>"))
    }

    @Test
    fun promptDropsUnsentBlocks() {
        assertEquals("<content>\n雨停了。\n</content>\n\n<recap>雨停</recap>", Tags.prompt(reply))
    }

    @Test
    fun displayHidesPresetLeftovers() {
        // 预设自带的元信息块（构思、备忘、吐槽、注释里的弹幕页脚）卡没给正则渲染时，别把作者心里话念给玩家。
        val leftover = """<konatan_planning~>
构思内容
</konatan_planning~>

“我看过你跳舞。”

<erii_memo>
- 章节：第一幕
</erii_memo>

<details><summary>平行事件详情</summary>美铃趴着。</details>

<!-- Technical Footer Start
<danmu>【悲报】</danmu>
Technical Footer End -->

<tucao>
下次注意别让好感跳太快。
</tucao>"""
        assertEquals("“我看过你跳舞。”\n\n<details><summary>平行事件详情</summary>美铃趴着。</details>", Tags.display(leftover))
        // 卡的标签（<Time>、<Kotone>）不认识也留着，交给卡正则。
        assertEquals("<Time>14:08</Time>", Tags.display("<Time>14:08</Time>"))
        // 回传时同样去掉：不带这些块，模型下一轮就不容易照着再写一遍。
        assertTrue("tucao" !in Tags.prompt(leftover))
        assertFalse("构思内容" in Tags.prompt(leftover))
    }

    @Test
    fun parsesContentAndOptions() {
        assertEquals("雨停了。", Tags.content(reply))
        assertEquals("雨停了。", Tags.content("<think>想</think>\n雨停了。\n<options>\n出门\n</options>"))
        assertEquals(listOf("出门", "留下"), Tags.options(reply))
        assertEquals(listOf("推门", "喊人", "等待"), Tags.options("<options>\n- 推门\n选项二：喊人\n<option>等待</option>\n</options>"))
        assertTrue(Tags.options("没有选项").isEmpty())
    }

    @Test
    fun findsOldTags() {
        val text = "正文写在<game>里，选项放 <choice>…</choice>，思考用 <think_nya~>。<details><summary>摘要</summary></details><gamer>"
        assertEquals(listOf("<game>→<content>", "<think_nya~>→<think>", "<choice>→<options>"), Tags.aliases(text))
        assertTrue(Tags.aliases("<content>好</content><options>").isEmpty())
        // 吐槽、弹幕这类非通用块不改名（各家功能不同，名字留给卡自己的正则），但卡没渲染掉的残余不能当正文念出来。
        assertTrue(Tags.aliases("<tucao>哈</tucao><danmu>弹</danmu>").isEmpty())
        assertEquals("", Tags.display("<tucao>哈</tucao>"))
    }

    @Test
    fun regexMustAcceptUnifiedTags() {
        val scripts = CardRegex.parse(
            Json.parseToJsonElement(
                """[{"scriptName":"旧选项","findRegex":"/<choice>([\\s\\S]*?)<\/choice>/g","replaceString":"$1","placement":[2]},
                    {"scriptName":"两种都认","findRegex":"/<(?:game|content)>([\\s\\S]*?)<\/(?:game|content)>/g","replaceString":"$1","placement":[2]},
                    {"scriptName":"无关","findRegex":"/<status\\/>/g","replaceString":"","placement":[2]}]""",
            ) as JsonArray,
        )
        assertEquals(listOf("「旧选项」只认 <choice>，不认 <options>"), Tags.regexGaps(scripts))
    }

    @Test
    fun backgroundStagesReadContentOnly() {
        val turns = listOf(Turn("user", "<content>我推门</content>"), Turn("assistant", "<think>想</think>\n<content>门开了。</content>\n<options>\n退后\n</options>"))
        assertEquals("【玩家】\n<content>我推门</content>\n\n【艾拉】\n门开了。", Stages.transcript(turns, "艾拉", ""))
    }

    @Test
    fun runtimeAcceptsOldSpellings() {
        // 聊天预设不改：预设叫模型写旧标签时，显示、回传、取正文照统一标签处理。
        val old = "<thinking>想</thinking>\n<game>\n雨停了。\n</game>\n<choice>\n出门\n留下\n</choice>"
        assertEquals("雨停了。", Tags.display(old))
        assertEquals("<game>\n雨停了。\n</game>", Tags.prompt(old))
        assertEquals("雨停了。", Tags.content(old))
        assertEquals(listOf("出门", "留下"), Tags.options(old))
        assertEquals("<think_nya~x", Tags.display("<think_nya~x"))
        assertEquals("", Tags.display("<think_nya~>还在想"))
        assertEquals("<gamer>x</gamer>", Tags.display("<gamer>x</gamer>"))
    }

    @Test
    fun leftoversSkipExplanations() {
        val text = "正文包在 <content> 里，卡原文的 <game> 以统一标签为准。\n把旧标签 <choice> 改写为 <options>。\n状态写在 <statusbar> 里。"
        assertEquals(listOf("<statusbar>→<status>"), Tags.leftovers(text))
        assertEquals(listOf("<game>→<content>"), Tags.leftovers("每轮输出 <game>…</game>"))
    }

    @Test
    fun withoutOptionsCutsTheBlockBeforeParsingSql() {
        val reply = "INSERT INTO a (x) VALUES (1);\n<options>\n问路\n坐下\n</options>"
        assertEquals("INSERT INTO a (x) VALUES (1);", Tags.withoutOptions(reply).trim())
        assertEquals(listOf("问路", "坐下"), Tags.options(reply))
        assertEquals("没有选项的回复原样返回", "INSERT INTO a (x) VALUES (1);", Tags.withoutOptions("INSERT INTO a (x) VALUES (1);"))
    }

    @Test
    fun guideListsEveryTag() {
        val guide = Tags.guide()
        Tags.ALL.forEach { assertTrue(guide.contains("<${it.name}>…</${it.name}>")) }
    }
}
