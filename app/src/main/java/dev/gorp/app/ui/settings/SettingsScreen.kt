package dev.gorp.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.Motion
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
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.page
import dev.gorp.app.ui.nav.SettingsPage

/**
 * 全局设置：[initial] 为 null 时先进总列表，点一行进对应分页，返回回到总列表；
 * 直接跳进某一页（卡库抽屉、「配置模型」）时，返回就离开设置。改动立即生效。
 * 图库不在这里，是独立页面。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, initial: SettingsPage? = null) {
    val app = LocalContext.current.applicationContext as GoRPApp
    var tab by rememberSaveable { mutableStateOf(initial) }
    val fromRoot = initial == null
    val up = { if (tab != null && fromRoot) tab = null else onBack() }
    BackHandler(tab != null && fromRoot) { tab = null }
    Scaffold(
        containerColor = Color.Transparent,
        modifier = Modifier.page(),
        topBar = {
            PageHeader(
                title = tab?.label ?: "设置",
                onBack = up,
            )
        },
    ) { padding ->
        // 进出分页：轻微横移加淡入，强 ease-out；返回比进入快。
        AnimatedContent(
            tab,
            transitionSpec = {
                val forward = (targetState?.ordinal ?: -1) > (initialState?.ordinal ?: -1)
                (fadeIn(tween(Motion.Small, easing = EaseOutStrong)) + slideInHorizontally(tween(Motion.Small, easing = EaseOutStrong)) { if (forward) it / 10 else -it / 10 }) togetherWith
                    fadeOut(tween(Motion.Exit, easing = EaseOutStrong))
            },
            modifier = Modifier.padding(padding),
            label = "settings",
        ) { page ->
            when (page) {
                null -> SettingsRoot(app) { tab = it }
                SettingsPage.MODELS -> ServiceList(app)
                SettingsPage.PRESETS -> PresetList(app.presets)
                SettingsPage.SHEETS -> SheetList(app.sheets)
                SettingsPage.IMAGES -> ImageList(app.images, app.settings, app.setups) { tab = SettingsPage.MODELS }
                SettingsPage.WRITING -> WritingPanel(app)
                SettingsPage.PLUGINS -> PluginPanel(app)
                SettingsPage.USER -> UserPanel(app)
                SettingsPage.GENERAL -> GeneralPanel(app)
            }
        }
    }
}

/** 总列表：两组，常用的在上；右边灰字是当前默认。 */
@Composable
private fun SettingsRoot(app: GoRPApp, onOpen: (SettingsPage) -> Unit) {
    val preset by app.presets.active.collectAsStateWithLifecycle()
    val sheets by app.sheets.active.collectAsStateWithLifecycle()
    val models by app.settings.profiles.collectAsStateWithLifecycle()
    val values = mapOf(
        // 一个模型都没配时 config 是空配置，label 会回落到厂商默认模型名（deepseek-chat），
        // 看起来像「已经配好了」，和对话页的「模型未配置」自相矛盾。
        SettingsPage.MODELS to remember(models) { if (models.isEmpty()) "未配置" else app.settings.config.label },
        SettingsPage.PRESETS to (preset?.name ?: "不用"),
        SettingsPage.SHEETS to sheets.ifEmpty { "不填" },
    )
    val pages = SettingsPage.entries
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        listOf(pages.take(5), pages.drop(5)).forEach { group ->
            item(key = group.first().name) {
                Group {
                    group.forEach { page ->
                        NavRow(page.label, values[page], first = page == group.first(), leading = { Monogram("", page.icon) }) { onOpen(page) }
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
