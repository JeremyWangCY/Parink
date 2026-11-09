package dev.gorp.app.chat

import dev.gorp.app.data.card.CardProfiles.Check
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第 1 组第三次实测的引擎问题：召回恒空、EJS 改坏编译不过、think 并层、别的卡专属条目、回修逐项保留。合成数据。 */
class EngineFixesTest {
    private fun json(text: String) = JsonPrimitive(text).toString()

    // ---- 1. 召回：真实构思回复 → Stages.planned → Recall.of ----

    private val template = Sheets.importTemplate(
        """{"sheet_b":{"name":"场景物件表","sourceData":{"note":"","ddl":${json("CREATE TABLE scene_props ( -- 场景物件表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  prop_name TEXT, -- 物件名称\n  state TEXT -- 状态\n);")}},"exportConfig":{"enabled":true,"splitByRow":true}}}""",
    )
    private val data: TableData = mapOf(
        "scene_props" to listOf(
            mapOf("row_id" to "1", "prop_name" to "陶瓷茶壶", "state" to "缺口"),
            mapOf("row_id" to "2", "prop_name" to "折叠椅", "state" to "吱呀"),
        ),
    )

    @Test fun recallFromRealPlannerReplyPicksTableRows() {
        val lights = TableLights.entries(template, data)
        val reply = "<plan>\n本轮走向：\n- 她把茶壶推过来\n</plan>\n<recall>陶瓷茶壶（桌上那只，有缺口）</recall>"
        val planned = Stages.planned(reply)!!
        val recalled = Recall.of(planned, lights)
        assertEquals(listOf("陶瓷茶壶"), recalled.items.map { it.entry.title })
        assertTrue(recalled.unknown.isEmpty())
        assertEquals("构思召回 1 条：陶瓷茶壶", Recall.report(true, planned.recall, recalled))
        // 之前的写法：把已剥过标签的内文再找一次 <recall>，永远是空的。
        assertTrue(Recall.of(planned.recall, lights).items.isEmpty())
    }

    // ---- 2. EJS 括号配对 ----

    private val ejs = """<%_{
const mp = getvar('stat_data.灵力');
if (mode === '怪谈') {
    const ops = [];
    if (mp <= 0) { ops.push({ "op": "replace" }); }
    const s = "字符串里的 { 不算";
    // 注释里的 } 也不算
_%>
<Result>
<%_ if (mp <= 0) { _%>
失败
<%_ } else { _%>
成功
<%_ } _%>
<%_ if (ops.length) { _%>
<%- JSON.stringify(ops) %>
<%_ } _%>
<%_ } _%>
</Result>
<%_ } _%>"""

    @Test fun ejsCheckFindsTheDroppedClosingTag() {
        assertNull(EjsCheck.problem(ejs))
        assertNull(EjsCheck.problem("没有模板的纯文字 { 随便"))
        // 改写时删掉 ops 那段，连带多删了一个 <% } %>：ejs 编译时外层 try { … } catch 对不上。
        val broken = ejs.replace("<%_ if (ops.length) { _%>\n<%- JSON.stringify(ops) %>\n<%_ } _%>\n<%_ } _%>\n", "")
        assertTrue(EjsCheck.problem(broken)!!.contains("少了 1 个 `}`"))
        assertNotNull(EjsCheck.problem("<% } %>多出来"))
        assertNull(EjsCheck.problem("<%# 注释里的 { 不算 %><%% 字面量 { %>"))
    }

    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"夜行社","description":"放学后的怪谈社，社长是早川铃。","first_mes":"早川铃推开活动室的门。","character_book":{"entries":[
            {"id":1,"comment":"改写判定","constant":true,"content":${json(ejs)}},
            {"id":2,"comment":"旧的坏模板","constant":true,"content":"<% if (a) { %>没有闭合"}]}}}""",
        ).jsonObject,
    )

    @Test fun bookEditThatBreaksEjsIsSentBack() {
        val entries = card.book!!.entries
        val broken = ejs.replace("<%_ } _%>\n</Result>", "</Result>")
        val error = assertThrows(IllegalArgumentException::class.java) {
            BookEdits.parse(Workbench.parseJson("""[{"index":0,"action":"edit","content":${json(broken)}}]"""), entries)
        }
        assertTrue(error.message!!.contains("EJS 编译不过"))
        // 原文本来就对不上的条目，改写不因此被拒；改对的照收。
        BookEdits.parse(Workbench.parseJson("""[{"index":1,"action":"edit","content":"<% if (a) { %>还是没闭合"}]"""), entries)
        BookEdits.parse(Workbench.parseJson("""[{"index":0,"action":"edit","content":${json(ejs.replace("成功", "成功，不耗灵力"))}}]"""), entries)
        assertThrows(IllegalArgumentException::class.java) {
            BookEdits.parse(Workbench.parseJson("""[{"action":"add","comment":"新模板","constant":true,"content":"<% if (x) { %>半截"}]"""), entries)
        }
    }

    // ---- 3. think 并层 ----

    @Test fun thinkLayersMergeEvenWithTextBetween() {
        val raw = "<think>\n正式写正文前先思考，思考需用<konatan_planning~> </konatan_planning~>包裹。\n<konatan_planning~>{{getvar::flag}}\n✿ 步.0 回顾\n</konatan_planning~>\n</think>\n正文"
        val out = PresetTune.unifyThink(raw)
        assertEquals("<think>\n正式写正文前先思考，思考需用<think> </think>包裹。\n{{getvar::flag}}\n✿ 步.0 回顾\n</think>\n正文", out)
        assertEquals(Regex("<think>").findAll(out).count(), Regex("</think>").findAll(out).count())
        // 紧挨着的照旧连空白一起并。
        assertEquals("<think>计划</think>正文", PresetTune.unifyThink("<think>\n<konatan_planning~>计划</konatan_planning~>\n</think>正文"))
    }

    private fun preset(vararg prompts: Triple<String, String, String>): Preset = Preset.parse(
        "合成预设",
        Json.parseToJsonElement(
            """{"prompts":[${prompts.joinToString(",") { (id, name, content) -> """{"identifier":"$id","name":"$name","role":"system","content":${Json.encodeToString(String.serializer(), content)}}""" }}],
              "prompt_order":[{"character_id":100001,"order":[${prompts.joinToString(",") { """{"identifier":"${it.first}","enabled":true}""" }}]}]}""",
        ).jsonObject,
    )

    @Test fun thinkUnbalancedNamesTheEntry() {
        val p = preset(Triple("a", "思考步骤", "<think>\n说明\n<think>步骤\n</think>"), Triple("b", "正常", "<think>好</think>"), Triple("c", "提及", "用<think></think>包裹"))
        assertEquals(listOf("思考步骤"), PresetTune.thinkUnbalanced(p))
    }

    // 预设把开标签写在「思维链」那条、闭合交给模型续写，是预填充，逐条数会全判成错。
    @Test fun thinkMayOpenInOneEntryAndCloseInAnother() {
        val p = preset(
            Triple("a", "思维链开始", ""),
            Triple("b", "卡思维链", "小此准备好啦。<think>{{getvar::lan2}}\n"),
            Triple("c", "正文要求", "思考结束</think>后紧跟正文"),
        )
        assertEquals(emptyList<String>(), PresetTune.thinkUnbalanced(p))
        // 末尾留一个没闭合的开标签也是合法的起点。
        assertEquals(emptyList<String>(), PresetTune.thinkUnbalanced(preset(Triple("d", "只有开", "<think>开始想"))))
    }

    @Test fun thinkExtraCloseIsReported() {
        val p = preset(Triple("a", "正文", "先写正文</think>再继续"), Triple("b", "正常", "<think>好</think>"))
        assertEquals(listOf("正文"), PresetTune.thinkUnbalanced(p))
    }

    // ---- 4. 别的卡专属条目 ----

    private val foreignPreset = preset(
        Triple("memo", "思考-角色备忘", "每轮最后输出 <hoshi_memo>星野澪的备忘：章节、锚点</hoshi_memo>"),
        Triple("rw", "改写规则", "{{user}} 不是白石蓮，不要照原著走。"),
        Triple("ok", "通用备忘", "每轮输出主角的备忘和{{char}}的心声。"),
        Triple("own", "本卡", "早川铃的日记每轮写一句。"),
    )

    @Test fun foreignEntriesAreDetectedAndClosed() {
        val found = PresetTune.foreign(foreignPreset, card)
        assertEquals(mapOf("memo" to listOf("星野澪"), "rw" to listOf("白石蓮")), found)
        val tune = PresetTune.decide(Json.parseToJsonElement("""{"person":"第三人称","offWhy":"别的作品的思考步骤"}"""), foreignPreset, null, found)
        val tuned = PresetTune.apply(foreignPreset, tune)
        assertEquals(listOf("ok", "own"), tuned.prompts.filter { it.enabled }.map { it.identifier })
        assertTrue(PresetTune.foreign(tuned, card).isEmpty())
        assertTrue(Workbench.describeTune(tune, foreignPreset).contains("关掉别的卡专属：「思考-角色备忘」、「改写规则」（别的作品的思考步骤）"))
        // 模型说要留的就留着，验收照样报出来。
        val keep = PresetTune.decide(Json.parseToJsonElement("""{"person":"第三人称","keep":["rw"]}"""), foreignPreset, null, found)
        assertEquals(setOf("rw"), PresetTune.foreign(PresetTune.apply(foreignPreset, keep), card).keys)
        assertTrue(Workbench.tuneTask(foreignPreset, null, found).contains("memo「思考-角色备忘」（星野澪）"))
    }

    // ---- 5. 回修逐项保留 ----

    @Test fun fixRoundKeepsFixedItemsAndRevertsOnlyTheStepThatBrokeSomething() {
        val before = listOf(Check("A", false), Check("B", false), Check("C", true))
        val after = listOf(Check("A", true), Check("B", true), Check("C", false), Check("D", false))
        assertEquals(setOf("A", "B"), InitFlow.fixedItems(before, after))
        assertEquals(setOf("C", "D"), InitFlow.newlyFailing(before, after))
        // 三步：第二步让程序检查 C 没过，退回它；其余照套。
        val (state, dropped) = InitFlow.replay(
            emptySet<String>(), listOf("fix-A", "break-C", "fix-B"),
            apply = { s, step -> s + step },
            failing = { s -> if ("break-C" in s) setOf("C") else emptySet() },
            watch = setOf("C"),
        )
        assertEquals(setOf("fix-A", "fix-B"), state)
        assertEquals(listOf("break-C"), dropped)
        // 套不上的一步也算退回。
        assertEquals(listOf("x"), InitFlow.replay(0, listOf("x", "y"), { s, step -> if (step == "x") null else s + 1 }, { emptySet() }, setOf("C")).second)
    }

    @Test fun fixRoundKeepsPartialFixWhenTheSameItemFailsForANewReason() {
        val before = listOf(Check("填表段列名", false, "update 用英文列名"), Check("文风", true))
        // 同一项换了理由，没有新增未过项：部分修复，留。
        val reworded = listOf(Check("填表段列名", false, "检定建议表缺「属性/难度」列"), Check("文风", true))
        assertEquals(setOf("填表段列名"), Workbench.reworded(before, reworded))
        assertTrue(Workbench.keepFix(before, reworded))
        // 理由一字不差（只差空白）：没变化，撤回。
        val same = listOf(Check("填表段列名", false, " update 用英文列名 "), Check("文风", true))
        assertTrue(Workbench.reworded(before, same).isEmpty())
        assertFalse(Workbench.keepFix(before, same))
        // 换了理由，但冒出新的未过项：撤回。
        val worse = listOf(Check("填表段列名", false, "检定建议表缺列"), Check("文风", false, "文风条目没开"))
        assertFalse(Workbench.keepFix(before, worse))
        // 修好了一项：留（原来的规则）。
        assertTrue(Workbench.keepFix(before, listOf(Check("填表段列名", true), Check("文风", true))))
        // 修好一项又冒出一项（未过数不变）：仍按修好项留，冒出的交给下一轮。
        assertTrue(Workbench.keepFix(before, listOf(Check("填表段列名", true), Check("文风", false, "x"))))
    }

    @Test fun partialFixLeavesTheRunFixableForTheNextRound() {
        val review = listOf(Check("填表段列名", false, "检定建议表缺列"))
        val partial = Workbench.Fix(1, 1, "部分修复", kept = true)
        assertTrue(Workbench.Run("m", review = review, fixes = listOf(partial)).fixable)
        assertFalse(Workbench.Run("m", review = review, fixes = List(Workbench.FIX_ROUNDS) { partial }).fixable)
    }

    @Test fun repeatedGuideLabelIsMerged() {
        assertEquals("填表：每轮更新任务表", Workbench.Guidance.dedupe("填表：填表：每轮更新任务表"))
        assertEquals("填表: 每轮", Workbench.Guidance.dedupe("填表: 填表: 每轮"))
        assertEquals("填表：每轮", Workbench.Guidance.dedupe("填表：每轮"))
        val guidance = Workbench.guidance(Workbench.parseJson("""{"plan":"构思","write":"正文 <content>","update":"填表：填表：更新","summary":"总结","review":"评审"}"""))
        assertEquals("填表：更新", guidance.update)
    }
}
