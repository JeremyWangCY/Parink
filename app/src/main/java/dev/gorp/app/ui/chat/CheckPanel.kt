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
import androidx.compose.foundation.text.BasicTextField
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
import dev.gorp.app.chat.DiceCommands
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
 * 主动检定：对象（主角或表里的任意人物）、属性（表里的或手填）、难度（三档），掷完把结果交给 [onRolled]，
 * 由输入框插到光标处。属性是百分制成功概率，检定掷 1d100；难度决定门槛，不是加在骰点上的修正。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CheckPanel(load: suspend () -> Pair<DiceBook, String>, onDismiss: () -> Unit, onRolled: (CheckRoller.Result) -> Unit) {
    val loaded by produceState<Pair<DiceBook, String>?>(null) { value = runCatching { load() }.getOrNull() }
    val hero = loaded?.second.orEmpty()
    // 主角信息表整表常驻，行名固定叫「主角」；把玩家本名认回那一行由属性书统一做，面板不另写一套别名。
    val book = loaded?.first?.forHero(hero)
    val roster = remember(loaded) {
        (listOf(hero.ifBlank { "主角" }) + book?.roster().orEmpty())
            .map(String::trim).filter(String::isNotEmpty)
            .distinctBy { book?.resolve(it) ?: it }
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
    // 难度决定门槛（普通 ≤目标、困难 ≤目标/2、极难 ≤目标/5）；选中后直接把门槛数字写出来。
    // 手填的属性不在表里也照样要掷，所以门槛一律按查到的值算，查不到就是手填的 50，
    // 和 [CheckRoller.roll] 用的同一个数——不能上面只写「普通」、下面按 50 掷。
    var difficulty by remember { mutableStateOf(DIFFICULTIES.first()) }
    val target = book?.value(who, attribute.trim())
    val basis = CheckRoller.targetOf(target)
    val manualTarget = target == null && attribute.isNotBlank()
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding().padding(SheetPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("检定", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pick(who, roster.map { it to it }, Modifier.weight(1f)) { who = it }
                if (attributes.isNotEmpty()) Pick<String?>(
                    attribute.takeIf { !manual }?.takeIf { key -> key in attributes },
                    listOf<Pair<String?, String>>(null to "手填…") + attributes.map { (k, v) ->
                        // 表里数值就是 d100 的目标值，直接写出来，不用再折算成别的骰制。
                        k to "$k $v"
                    },
                    Modifier.weight(1f),
                ) { picked ->
                    if (picked == null) manual = true else { manual = false; attribute = picked }
                }
            }
            // 手填属性用和下拉同一套描边样式（原来下拉描边、输入框填充，一张表单两套样式）。
            if (manual) OutlineField(attribute, { attribute = it }, placeholder = "属性", modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("难度", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Pick(
                    difficulty,
                    DIFFICULTIES.map { level ->
                        level to "${level.label} ≤${level.threshold(basis)}"
                    },
                    Modifier.weight(1f),
                ) { difficulty = it }
            }
            if (manualTarget) Text(
                "表里没有这项，按 ${CheckRoller.DEFAULT_TARGET} 算",
                style = MaterialTheme.typography.labelMedium,
                color = LocalTones.current.faint,
            )
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = attribute.isNotBlank(),
                saveLabel = "掷骰",
                onSave = {
                    val shown = who.takeUnless { CheckRoller.isHero(it, hero) }
                    onRolled(CheckRoller.roll(shown, attribute, target, difficulty.label))
                },
            )
        }
    }
}

/** 难度三档：默认普通，门槛统一由 [DiceCommands.Difficulty.threshold] 算。 */
private val DIFFICULTIES = listOf(
    DiceCommands.Difficulty.REGULAR,
    DiceCommands.Difficulty.HARD,
    DiceCommands.Difficulty.EXTREME,
)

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
