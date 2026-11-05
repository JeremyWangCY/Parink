package dev.gorp.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import dev.gorp.app.ui.theme.EaseOutStrong
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import dev.gorp.app.ui.theme.pressScale
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.data.llm.Provider
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.page

/** 设置的九个分页，顺序就是下标，抽屉里直接跳分页也用这个下标；第 9 项（下标 8）是图库。 */
private val PAGES = listOf(
    "模型" to Icons.Outlined.SmartToy, "预设" to Icons.Outlined.Description, "表格" to Icons.Outlined.TableChart,
    "插图" to Icons.Outlined.Image, "写作" to Icons.Outlined.EditNote, "插件" to Icons.Outlined.Extension, "用户" to Icons.Outlined.Person, "通用" to Icons.Outlined.Settings,
    "图库" to Icons.Outlined.PhotoLibrary,
)

/**
 * 全局设置：[initial] 小于 0 时先进总列表，点一行进对应分页，返回回到总列表；
 * 从抽屉直接跳进来的分页，返回就离开设置。改动立即生效。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, initial: Int = -1, onOpenChat: (String, Long?) -> Unit = { _, _ -> }) {
    val app = LocalContext.current.applicationContext as GoRPApp
    var tab by rememberSaveable { mutableIntStateOf(initial) }
    val fromRoot = initial < 0
    val up = { if (tab >= 0 && fromRoot) tab = -1 else onBack() }
    BackHandler(tab >= 0 && fromRoot) { tab = -1 }
    Scaffold(
        containerColor = Color.Transparent,
        modifier = Modifier.page(),
        topBar = {
            androidx.compose.material3.CenterAlignedTopAppBar(
                title = { Text(PAGES.getOrNull(tab)?.first ?: "设置", style = MaterialTheme.typography.titleMedium) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = { IconButton(onClick = up) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") } },
            )
        },
    ) { padding ->
        // 进出分页：轻微横移加淡入，强 ease-out；返回比进入快。
        AnimatedContent(
            tab,
            transitionSpec = {
                val forward = targetState > initialState
                (fadeIn(tween(220, easing = EaseOutStrong)) + slideInHorizontally(tween(220, easing = EaseOutStrong)) { if (forward) it / 8 else -it / 8 }) togetherWith
                    fadeOut(tween(120, easing = EaseOutStrong))
            },
            modifier = Modifier.padding(padding),
            label = "settings",
        ) { page ->
            when (page) {
                -1 -> SettingsRoot(app) { tab = it }
                0 -> ServiceList(app)
                1 -> PresetList(app.presets)
                2 -> SheetList(app.sheets)
                3 -> ImageList(app.images)
                4 -> WritingPanel(app)
                5 -> PluginPanel(app)
                6 -> UserPanel(app)
                8 -> dev.gorp.app.ui.gallery.GalleryScreen(onOpenChat = onOpenChat)
                else -> GeneralPanel(app)
            }
        }
    }
}

/** 总列表：两组，常用的在上；右边灰字是当前默认。 */
@Composable
private fun SettingsRoot(app: GoRPApp, onOpen: (Int) -> Unit) {
    val preset by app.presets.active.collectAsStateWithLifecycle()
    val sheets by app.sheets.active.collectAsStateWithLifecycle()
    val models by app.settings.profiles.collectAsStateWithLifecycle()
    val values = mapOf(
        0 to remember(models) { app.settings.config.label },
        1 to (preset?.name ?: "不用"),
        2 to sheets.ifEmpty { "不填" },
        8 to "全部对话的插图",
    )
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        listOf(0..4, 5..8).forEach { range ->
            item {
                Group {
                    range.forEach { index ->
                        val (title, icon) = PAGES[index]
                        NavRow(title, values[index], first = index == range.first, leading = { Monogram("", icon) }) { onOpen(index) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    type: KeyboardType = KeyboardType.Text,
    modifier: Modifier = Modifier.fillMaxWidth(),
    placeholder: String? = null,
    enabled: Boolean = true,
) {
    FilledField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        modifier = modifier,
        enabled = enabled,
    )
}
