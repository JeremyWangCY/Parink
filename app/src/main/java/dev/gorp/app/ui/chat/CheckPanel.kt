package dev.gorp.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.CheckRoller
import dev.gorp.app.chat.DiceBook
import dev.gorp.app.ui.settings.FilledField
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
    var difficulty by remember { mutableStateOf("") }
    ModalBottomSheet(dragHandle = null, 
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalTones.current.page,
    ) {
        Column(Modifier.imePadding().padding(SheetPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pick(who, roster.map { it to it }, Modifier.weight(1f)) { who = it }
                if (attributes.isNotEmpty()) Pick<String?>(
                    attribute.takeIf { !manual }?.takeIf { key -> key in attributes },
                    listOf<Pair<String?, String>>(null to "手填…") + attributes.map { (k, v) -> k to "$k $v" },
                    Modifier.weight(1f),
                ) { picked ->
                    if (picked == null) manual = true else { manual = false; attribute = picked }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (manual) FilledField(attribute, { attribute = it }, Modifier.weight(1f), label = { Text("属性") }, singleLine = true)
                FilledField(
                    difficulty, { difficulty = it }, Modifier.weight(1f), label = { Text("难度") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = attribute.isNotBlank(),
                saveLabel = "掷骰",
                onSave = {
                    val shown = who.takeUnless { CheckRoller.isHero(it, hero) }
                    onRolled(CheckRoller.roll(shown, attribute, book?.value(who, attribute.trim()), difficulty.ifBlank { null }))
                },
            )
        }
    }
}
