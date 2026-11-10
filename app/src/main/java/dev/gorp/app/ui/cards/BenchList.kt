package dev.gorp.app.ui.cards

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.gorp.app.GoRPApp
import dev.gorp.app.ui.settings.Tag
import dev.gorp.app.ui.settings.WorkbenchSheet
import dev.gorp.app.ui.theme.Blank
import dev.gorp.app.ui.theme.Hairline
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.PageHeader
import dev.gorp.app.ui.theme.page
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.serif

/** 工作台页：每张卡一行，带初始化状态，点开这张卡的工作台。 */
@Composable
fun BenchList(
    onConfigureModel: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    model: CardLibraryViewModel = viewModel(),
) {
    val tones = LocalTones.current
    val app = LocalContext.current.applicationContext as GoRPApp
    val loaded by model.cards.collectAsStateWithLifecycle()
    val cards = loaded.orEmpty()
    val covers by model.covers.collectAsStateWithLifecycle()
    val initialized by model.initialized.collectAsStateWithLifecycle()
    val status by app.workbench.status.collectAsStateWithLifecycle()
    // 旋转、切深色后工作台面板还开着。
    var bench by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.import(uris)
    }
    Column(modifier.fillMaxSize().page()) {
        PageHeader(title = "工作台", leading = leading)
        if (loaded != null && cards.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Blank("还没有角色卡", action = "导入角色卡", onAction = { picker.launch(CARD_TYPES) }, secondAction = "配置模型", onSecondAction = onConfigureModel)
            }
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            // 只有一组，不挂分组标题；顶上留出原来标题的间距。
            item(key = "h:bench") { Spacer(Modifier.height(8.dp)) }
            items(cards, key = { it.id }) { card ->
                val press = remember { MutableInteractionSource() }
                Row(
                    Modifier.fillMaxWidth().pressScale(press).clickable(interactionSource = press, indication = LocalIndication.current) { bench = card.id }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(card.id, card.name, card.id in covers, model, Modifier.size(40.dp, 56.dp))
                    Text(
                        card.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall.serif().copy(fontSize = 17.sp, lineHeight = 24.sp),
                        modifier = Modifier.weight(1f).padding(start = 14.dp),
                    )
                    // 四种状态都要有字；已初始化 / 出错用徽标，运行中蓝字，未初始化灰字。
                    val state = status[card.id]
                    when {
                        state?.running == true -> Text(state.step?.label ?: "运行中", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        state?.error != null -> Tag("出错", warn = true)
                        card.id in initialized -> Tag("已初始化")
                        else -> Text("未初始化", style = MaterialTheme.typography.labelSmall, color = tones.faint)
                    }
                }
                Hairline(start = 54.dp)
            }
        }
    }
    bench?.let { id -> WorkbenchSheet(id) { bench = null } }
}
