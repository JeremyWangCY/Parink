package dev.gorp.app.ui.chat

import dev.gorp.app.ui.settings.BottomSheet
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import dev.gorp.app.ui.theme.Radius
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.CheckRoller
import dev.gorp.app.chat.DiceBook
import dev.gorp.app.ui.settings.Pick
import dev.gorp.app.ui.settings.SheetActions
import dev.gorp.app.ui.settings.SheetPadding
import dev.gorp.app.ui.theme.LocalTones

/** 输入框里的检定结果显示成小一号的淡色字；文字本身不变，光标映射一一对应。 */
internal object CheckMarks {
    fun styled(text: AnnotatedString, style: SpanStyle): AnnotatedString = buildAnnotatedString {
        append(text)
        CheckRoller.PATTERN.findAll(text.text).forEach { addStyle(style, it.range.first, it.range.last + 1) }
    }

    fun transform(text: AnnotatedString, style: SpanStyle) = TransformedText(styled(text, style), OffsetMapping.Identity)
}

/**
 * 主动检定：对象（主角或表里的任意人物）、属性（表里的或手填）、难度（可空），掷完把结果交给 [onRolled]，
 * 由输入框插到光标处。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CheckPanel(load: suspend () -> Pair<DiceBook, String>, onDismiss: () -> Unit, onRolled: (CheckRoller.Result) -> Unit) {
    val loaded by produceState<Pair<DiceBook, String>?>(null) { value = runCatching { load() }.getOrNull() }
    val book = loaded?.first
    val hero = loaded?.second.orEmpty()
    val roster = remember(loaded) {
        (listOf(hero.ifBlank { "主角" }) + book?.roster().orEmpty()).map(String::trim).filter(String::isNotEmpty).distinct()
    }
    var who by remember(roster) { mutableStateOf(roster.firstOrNull() ?: "主角") }
    val attributes = remember(book, who) { book?.attributes(who).orEmpty() }
    var attribute by remember { mutableStateOf("") }
    // 属性只有一个入口：表里有就用下拉，选了「手填」才原地变成输入框。
    // 原来是下拉和输入框并排、都叫「属性」、绑同一个值，看不出哪个是从表里选。
    var manual by remember { mutableStateOf(false) }
    LaunchedEffect(attributes) {
        when {
            attributes.isEmpty() -> { manual = true; attribute = "" }
            attributes.keys.none { it == attribute } -> { manual = false; attribute = attributes.keys.first() }
        }
    }
    // 难度是有范围的整数（1–40，默认 12 = 普通），用步进器；旁边标出对应的难度词。
    var difficulty by remember { mutableStateOf(CheckRoller.DEFAULT_DIFFICULTY) }
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding().padding(SheetPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("检定", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pick(who, roster.map { it to it }, Modifier.weight(1f)) { who = it }
                if (attributes.isNotEmpty()) Pick<String?>(
                    attribute.takeIf { !manual }?.takeIf { key -> key in attributes },
                    listOf<Pair<String?, String>>(null to "手填…") + attributes.map { (k, v) ->
                        // 表里可能是百分制（力量 52），检定掷的却是 d20：把 bonusOf 折算出的加值
                        // 一并写出来，52 和「难度 12」才看得出在同一套数上。
                        val bonus = CheckRoller.bonusOf(v)
                        k to "$k $v ${if (bonus >= 0) "+" else ""}$bonus"
                    },
                    Modifier.weight(1f),
                ) { picked ->
                    if (picked == null) manual = true else { manual = false; attribute = picked }
                }
            }
            // 手填属性用和下拉同一套描边样式（原来下拉描边、输入框填充，一张表单两套样式）。
            if (manual) OutlineField(attribute, { attribute = it }, placeholder = "属性", modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("难度", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { difficulty-- }, enabled = difficulty > 1) { Icon(Icons.Filled.Remove, contentDescription = "降低难度") }
                Text("$difficulty", style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.width(32.dp))
                IconButton(onClick = { difficulty++ }, enabled = difficulty < 40) { Icon(Icons.Filled.Add, contentDescription = "提高难度") }
                Text(difficultyName(difficulty), style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint, modifier = Modifier.width(36.dp))
            }
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = attribute.isNotBlank(),
                saveLabel = "掷骰",
                onSave = {
                    val shown = who.takeUnless { CheckRoller.isHero(it, hero) }
                    onRolled(CheckRoller.roll(shown, attribute, book?.value(who, attribute.trim()), difficulty.toString()))
                },
            )
        }
    }
}

/** 难度数字对应的词，和 [CheckRoller.difficultyOf] 的表一致（8 简单 / 12 普通 / 16 困难 / 20 极难）。 */
private fun difficultyName(value: Int): String = when {
    value <= 9 -> "简单"
    value <= 13 -> "普通"
    value <= 17 -> "困难"
    else -> "极难"
}

/** 和 [dev.gorp.app.ui.settings.Pick] 同样外观的单行输入：页底色、1dp 描边、小圆角。 */
@Composable
private fun OutlineField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val tones = LocalTones.current
    Row(
        modifier.clip(Radius.sm).background(tones.page).border(1.dp, tones.rule, Radius.sm).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = tones.faint)
            BasicTextField(
                value, onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
