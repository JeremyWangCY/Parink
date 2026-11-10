package dev.gorp.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 对话页弹层存成一行字再读回来：旋转重建后还是同一个弹层、同一楼 / 同一张图（审计 A6）。合成数据。 */
class ChatOverlayTest {
    @Test fun everyOverlayRoundTrips() {
        val all = listOf(
            ChatOverlay.Edit(12), ChatOverlay.Rewind(13), ChatOverlay.Debug(14), ChatOverlay.Review(15),
            ChatOverlay.Audit(16), ChatOverlay.Plan(17), ChatOverlay.Select(18), ChatOverlay.Refill(19),
            ChatOverlay.Prompt("img-a:1"), ChatOverlay.DeleteImage("img-b"),
            ChatOverlay.Rewrite, ChatOverlay.Setup, ChatOverlay.Gallery, ChatOverlay.Script, ChatOverlay.ReadingLayout,
            ChatOverlay.Find, ChatOverlay.Plugins, ChatOverlay.Stats, ChatOverlay.Toolbox, ChatOverlay.Dice,
            ChatOverlay.State, ChatOverlay.Branches,
        )
        all.forEach { assertEquals(it, ChatOverlay.decode(ChatOverlay.encode(it))) }
        // 编码互不相同，读回来不会串。
        assertEquals(all.size, all.map(ChatOverlay::encode).toSet().size)
    }

    @Test fun unknownOrBrokenTextMeansClosed() {
        assertNull(ChatOverlay.decode(""))
        assertNull(ChatOverlay.decode("Gone"))
        assertNull(ChatOverlay.decode("Edit:"))
        assertNull(ChatOverlay.decode("Edit:abc"))
    }

    @Test fun routeFollowsTheAgreedPattern() {
        assertEquals("chat/{id}?mid={mid}", ChatRoute.PATTERN)
        assertEquals("chat/c1", ChatRoute.of("c1"))
        assertEquals("chat/c1?mid=42", ChatRoute.of("c1", 42))
    }
}
