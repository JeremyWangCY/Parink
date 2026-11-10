package dev.gorp.app.data.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

/** 预设改名 / 删除后，卡设置里选的那一套不能变成悬空名字。 */
class CardSetupsStyleTest {
    @Test fun renameAndDeleteFollowEveryCard() {
        val dir = Files.createTempDirectory("gorp-setups").toFile()
        try {
            val setups = CardSetups(dir)
            setups.put("a", CardSetups.Setup(imageStyle = "旧"))
            setups.put("b", CardSetups.Setup(imageStyle = "旧"))
            setups.put("c", CardSetups.Setup(imageStyle = "别的"))
            setups.renameImageStyle("旧", "新")
            assertEquals("新", setups.get("a").imageStyle)
            assertEquals("新", setups.get("b").imageStyle)
            assertEquals("别的", setups.get("c").imageStyle)
            setups.renameImageStyle("新", null)
            assertNull(setups.get("a").imageStyle)
            assertNull(setups.get("b").imageStyle)
            assertEquals("别的", setups.get("c").imageStyle)
        } finally {
            dir.deleteRecursively()
        }
    }
}
