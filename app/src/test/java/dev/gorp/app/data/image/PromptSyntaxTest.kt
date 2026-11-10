package dev.gorp.app.data.image

import org.junit.Assert.assertEquals
import org.junit.Test

class PromptSyntaxTest {
    @Test fun naiWeightsBecomeSdWeights() {
        assertEquals("(smile:1.05), (crowd:0.91), (glowing eyes:1.3)", PromptSyntax.toSd("{smile}, [[crowd]], 1.3::glowing eyes::"))
        assertEquals("(red eyes:1.1)", PromptSyntax.toSd("{{red eyes}}"))
    }

    @Test fun sdWeightsBecomeNaiWeightsButTagParenthesesStay() {
        assertEquals("1.2::smile::, {blush}, ych (character)", PromptSyntax.toNai("(smile:1.2), (blush), ych (character)"))
    }

    @Test fun lorasArePickedOutAndStrippedWhereUnsupported() {
        assertEquals(
            listOf(PromptSyntax.Lora("detail", 0.6), PromptSyntax.Lora("style_b", 1.0)),
            PromptSyntax.loras("<lora:detail:0.6>, girl, <LORA:style_b:1>"),
        )
        assertEquals("girl, smile", PromptSyntax.forApi("girl, <lora:detail:0.6>, smile", ImageApi.NOVELAI))
        assertEquals("<lora:detail:0.6>, (smile:1.05)", PromptSyntax.forApi("<lora:detail:0.6>, {smile}", ImageApi.SD_WEBUI))
    }

    @Test fun naturalBackendsGetPlainWords() {
        assertEquals(
            "A girl smiles softly under neon lights.",
            PromptSyntax.forApi("<lora:x:1> A girl smiles (softly:1.2) under {neon} lights.", ImageApi.GEMINI),
        )
    }

    @Test fun dedupeDropsRepeatedTagsAndStrayCommas() {
        assertEquals("1girl, smile, red eyes", PromptSyntax.dedupe("1girl, smile, , 1Girl, red eyes, smile,"))
        // 带花括号 / :: 的写法整条不动：里面的逗号不是分隔符，拆了就坏了。
        assertEquals("{{a, b}}, c", PromptSyntax.dedupe("{{a, b}}, c"))
    }

    @Test fun replaceRulesRunLineByLine() {
        val rules = "1girl => 1girl, solo\n光剑 => glowing sword\nbad => "
        assertEquals(
            "1girl, solo, holding a glowing sword, hands",
            PromptSyntax.replace("1girl, holding a 光剑, bad hands", rules),
        )
        assertEquals("x", PromptSyntax.replace("x", ""))
    }
}
