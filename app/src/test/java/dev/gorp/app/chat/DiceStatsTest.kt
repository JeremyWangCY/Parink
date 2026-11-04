package dev.gorp.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 属性从这一楼的 MVU 变量（stat_data）里查：分角色的、不分角色的、带说明的 [值, "说明"]，查不到要失败。 */
class DiceStatsTest {
    private fun stat(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private val grouped = stat(
        """
        {"角色":{"艾拉":{"敏捷":65,"侦查":70,"力量":[50,"受过伤的右手"],"技能":{"闪避":40}},"警卫":{"敏捷":45,"侦查":35}},
         "体力":12,"时间":"黄昏"}
        """,
    )

    @Test fun listsCharactersFromTheRoleGroup() {
        assertEquals(listOf("艾拉", "警卫"), DiceStats.book(grouped).characters())
    }

    @Test fun readsAttributesWithDottedPaths() {
        val table = DiceStats.book(grouped).attributes("艾拉")
        assertEquals(65, table["敏捷"])
        assertEquals(50, table["力量"])
        assertEquals(40, table["技能.闪避"])
        assertNull(table["体力"])
    }

    @Test fun readsValuesByNameAndByPath() {
        val book = DiceStats.book(grouped)
        assertEquals(70, book.value("艾拉", "侦查"))
        assertEquals(70, book.value("艾拉", "角色.侦查"))
        assertEquals(40, book.value("艾拉", "技能.闪避"))
        assertEquals(45, book.value("警卫", "敏捷"))
        assertNull("警卫没有闪避", book.value("警卫", "闪避"))
        assertNull("没有这个角色", book.value("不存在", "敏捷"))
        assertNull("空属性名", book.value("艾拉", " "))
    }

    /** 不给角色名、而两个角色都有这个属性时，不能按顺序挑一个顶上，要抛错让调用方指定角色。 */
    @Test fun ambiguousAttributeWithoutCharacterIsAnError() {
        val book = DiceStats.book(grouped)
        // 艾拉 和 警卫 都有「敏捷」。
        val error = runCatching { book.value(DiceStats.GROUP, "敏捷") }.exceptionOrNull()
        assertNotNull("两个角色都有敏捷，应该报错", error)
        assertTrue(error is DiceException)
        assertTrue("要提示指定角色：${error?.message}", error?.message.orEmpty().contains("指定角色"))
        // 只有一个角色有的属性仍然可以直接取。
        assertEquals(40, book.value(DiceStats.GROUP, "技能.闪避"))
        // 给了角色名就正常。
        assertEquals(65, book.value("艾拉", "敏捷"))
        assertEquals(45, book.value("警卫", "敏捷"))
    }

    @Test fun plainVariablesWithoutRolesWork() {
        val flat = stat("""{"体力":12,"理智":60,"名字":"测试"}""")
        val book = DiceStats.book(flat)
        assertEquals(12, book.value(DiceStats.GROUP, "体力"))
        assertEquals(60, book.value("", "理智"))
        assertNull("「名字」是文字，不是属性", book.value(DiceStats.GROUP, "名字"))
        assertEquals(listOf(DiceStats.GROUP), book.characters())
    }

    @Test fun metaAndTextAreIgnored() {
        val withMeta = JsonObject(
            mapOf(
                "\$meta" to JsonObject(mapOf("strictSet" to JsonPrimitive(true))),
                "敏捷" to JsonPrimitive(55),
                "备注" to JsonPrimitive("快"),
            ),
        )
        val table = DiceStats.book(withMeta).attributes(DiceStats.GROUP)
        assertEquals(mapOf("敏捷" to 55), table)
    }

    @Test fun emptyVariablesGiveEmptyBook() {
        val book = DiceStats.book(null)
        assertEquals(emptyList<String>(), book.characters())
        assertNull(book.value("艾拉", "敏捷"))
        assertTrue(book.attributes("艾拉").isEmpty())
    }

    @Test fun rosterOnlyListsCharactersWithNumbers() {
        val mixed = stat("""{"角色":{"艾拉":{"敏捷":65},"备注":{"内容":"不是角色"}}}""")
        assertEquals(listOf("艾拉"), DiceStats.book(mixed).roster())
    }

    /** 服务层：查不到属性要抛 DiceException，查到就用它当目标值。 */
    @Test fun serviceFailsLoudlyOnMissingAttribute() {
        val service = DiceService(DiceLog(), { Random(1) })
        val error = runCatching { service.check("c1", grouped, Json.parseToJsonElement("""{"attribute":"闪避","name":"警卫"}""").jsonObject) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is DiceException)
        assertTrue(error!!.message!!.contains("闪避"))

        val result = service.check("c1", grouped, Json.parseToJsonElement("""{"attribute":"敏捷","name":"艾拉"}""").jsonObject)
        assertEquals(65, result.target)
        assertEquals("敏捷", result.attribute)
    }

    @Test fun serviceUsesExplicitTargetOverVariables() {
        val service = DiceService(DiceLog(), { Random(2) })
        val result = service.check("c1", grouped, Json.parseToJsonElement("""{"attribute":"敏捷","targetValue":20,"name":"艾拉"}""").jsonObject)
        assertEquals(20, result.target)
    }

    @Test fun serviceWithoutTargetAndAttributeFails() {
        val service = DiceService(DiceLog(), { Random(3) })
        val error = runCatching { service.check("c1", null, JsonObject(emptyMap())) }.exceptionOrNull()
        assertTrue(error is DiceException)
    }
}
