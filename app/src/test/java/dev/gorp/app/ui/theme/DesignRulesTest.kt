package dev.gorp.app.ui.theme

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「手札」的四条硬约束，靠扫源码钉住，只许越来越严：
 * 1. 颜色：一个强调色，只给主操作按钮（accentButton / tones.accent）；页面里不写色号。
 * 2. 字号：只有 FontScale 四档，页面里没有 `NN.sp` 字面量。
 * 3. 字体样式：没有手写体；等宽 / 斜体只在聊天正文渲染（代码块、*动作*）里出现。
 * 4. 阴影：没有模糊、没有发光；`.shadow(` 只在 Craft.kt 一处出口。
 */
class DesignRulesTest {
    private val root: File = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    private val ui = File(root, "dev/gorp/app/ui")

    private fun sources(): List<Pair<String, String>> =
        ui.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(ui).invariantSeparatorsPath to it.readText() }.toList()

    /** 去掉整行注释和块注释，只查代码。 */
    private fun code(text: String): String =
        text.replace(Regex("/\\*[\\s\\S]*?\\*/"), "").lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")

    private fun offenders(pattern: Regex, allowed: Set<String> = emptySet()): List<String> =
        sources().filter { (file, _) -> file !in allowed }
            .filter { (_, text) -> pattern.containsMatchIn(code(text)) }.map { it.first }

    @Test fun fontSizesAreOnlyTheFourTokens() {
        val bad = offenders(Regex("""\b\d+(\.\d+)?\.sp\b"""), allowed = setOf("theme/Theme.kt"))
        assertTrue("页面里不许写 sp 字面量，用 FontScale / MaterialTheme.typography：$bad", bad.isEmpty())
        val em = offenders(Regex("""fontSize\s*=\s*[\d.]+\.em"""))
        assertTrue("字号不许用 em 字面量：$em", em.isEmpty())
    }

    @Test fun colorsComeFromTokens() {
        // 地图遮罩是功能性的涂抹色，不属于界面配色。
        val bad = offenders(Regex("""Color\(0x"""), allowed = setOf("theme/Theme.kt", "theme/Craft.kt", "chat/MaskCanvas.kt", "cards/CardLibraryViewModel.kt"))
        assertTrue("页面里不许写色号，加到 Theme.kt 的 token：$bad", bad.isEmpty())
    }

    @Test fun accentColorIsOnlyForPrimaryActions() {
        // 强调色只在两处出口：accentButton()（主按钮）和 Composer 的发送键。
        val bad = offenders(Regex("""tones\.(accent|onAccent)|LocalTones\.current\.(accent|onAccent)"""), allowed = setOf("theme/Theme.kt", "chat/Composer.kt"))
        assertTrue("强调色只给主操作按钮：$bad", bad.isEmpty())
    }

    @Test fun noHandwritingFontAndNoExtraMonospaceOrItalic() {
        val hand = offenders(Regex("""FontFamily\.Cursive|\bHand\b"""))
        assertTrue("不用手写体：$hand", hand.isEmpty())
        // 聊天正文里的代码块 / *动作* 是内容本身的样式，不是界面标签。
        val mono = offenders(Regex("""FontFamily\.Monospace|FontStyle\.Italic"""), allowed = setOf("chat/RichText.kt"))
        assertTrue("等宽 / 斜体不许用在界面文字上：$mono", mono.isEmpty())
        val caps = offenders(Regex("""\.uppercase\(\)"""), allowed = setOf("cards/CardDetail.kt"))
        assertTrue("不用全大写做强调：$caps", caps.isEmpty())
    }

    @Test fun noWallpaperColors() {
        // 「壁纸取色」已删除：主题固定手札配色。
        val bad = offenders(Regex("""dynamicLightColorScheme|dynamicDarkColorScheme|setDynamic|appearance\.dynamic"""))
        assertTrue("不再取壁纸色：$bad", bad.isEmpty())
    }

    @Test fun lightOnly() {
        // 深色模式已移除：只有手札浅色。
        val bad = offenders(Regex("""isSystemInDarkTheme|darkColorScheme|DarkScheme|DarkTones|DarkCraft|\.isDark\b|Appearance\.Mode|UI_MODE_NIGHT_YES"""))
        assertTrue("不再有深色分支：$bad", bad.isEmpty())
    }

    @Test fun iconsComeFromTheGoRPSet() {
        // 图标统一走 GoRPIcons：不再直接用 Material 的 Icons.*，也不 import material-icons。
        val bad = offenders(Regex("""Icons\.(Filled|Outlined|AutoMirrored|Rounded|Default)|import androidx\.compose\.material\.icons"""))
        assertTrue("请用 GoRPIcons：$bad", bad.isEmpty())
    }

    @Test fun iconPaletteIsAWhitelistedExceptionOnlyIconsMayUse() {
        // 图标是「全站只有一个强调色」的唯一例外：六个第二色的颜色值只写在 Craft.kt，只有图标代码（GoRPIcons / Icon）能引用，
        // 界面控件、文字、页面都不许碰（它们仍然只有主强调色 + 暖中性色）。
        val bad = offenders(Regex("""IconHue|IconHues|\.icons\.of\(|LightCraft\.icons|craft\.icons"""), allowed = setOf("theme/Craft.kt", "theme/GoRPIcons.kt"))
        assertTrue("图标色板只给图标用：$bad", bad.isEmpty())
        // 色号只出现在 Theme.kt / Craft.kt（色板在 Craft.kt）；GoRPIcons.kt 里不写任何色号。
        val literals = offenders(Regex("""Color\(0x"""), allowed = setOf("theme/Theme.kt", "theme/Craft.kt", "chat/MaskCanvas.kt", "cards/CardLibraryViewModel.kt"))
        assertTrue("色号只许在主题里：$literals", literals.isEmpty())
    }

    @Test fun everyIconGoesThroughTheThemeIcon() {
        // 只有 theme.Icon 认得图标的第二色层；直接用 Material 的 Icon 会把第二色刷成单色。
        val bad = offenders(Regex("""import androidx\.compose\.material3\.Icon\b(?!Button|Toggle)"""), allowed = setOf("theme/Icon.kt"))
        assertTrue("请用 dev.gorp.app.ui.theme.Icon：$bad", bad.isEmpty())
    }

    @Test fun noBlurNoGlowAndOneShadowExit() {
        val blur = offenders(Regex("""\.blur\(|RenderEffect|BlurEffect"""))
        assertTrue("不用模糊 / 毛玻璃：$blur", blur.isEmpty())
        val shadow = offenders(Regex("""[.\s]shadow\("""), allowed = setOf("theme/Craft.kt"))
        assertTrue("阴影只走 softShadow：$shadow", shadow.isEmpty())
    }
}
