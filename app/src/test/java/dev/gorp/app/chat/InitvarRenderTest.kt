package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Test

class InitvarRenderTest {
    @Test
    fun displayOnlyRegexHidesInitvarInOpeningPreview() {
        val card = CharacterCard.from(Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"艾拉","first_mes":"艾拉在门口等你。\n<initvar>{\"体力\":[100,\"0-100\"],\"好感度\":0}</initvar>\n<mvu-status/>"}}""").jsonObject)
        val regex = Json.parseToJsonElement("""[{"scriptName":"隐藏初值","findRegex":"/<initvar>[\\s\\S]*?<\\/initvar>/g","replaceString":"","placement":[2],"markdownOnly":true,"promptOnly":false,"minDepth":null,"maxDepth":null}]""") as JsonArray
        val tools = WorkbenchTools(card, Workbench.material(card), null, { regex })
        val shown = runBlocking { tools.renderOpening.run(JsonObject(emptyMap())) }
        println(shown)
        assertFalse(shown, shown.contains("initvar"))
    }
}
