package dev.gorp.app.ui.chat

import androidx.compose.material3.BottomSheetDefaults
import dev.gorp.app.ui.settings.BottomSheet
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.image.Record
import dev.gorp.app.ui.gallery.GalleryGrid

/**
 * 单对话插画库：⋮「插图库」打开的底部弹层。全版本网格（含历史版本，标「历史版本」），
 * 点图开共用的 [IllustrationDetail]；版本切换 / 重抽 / 删除（二次确认）都走 [ChatViewModel]。
 * 「回到那一层」由 [onNavigateToFloor] 交给 ChatScreen 在本对话内滚动定位。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatGallerySheet(
    chatId: String,
    model: ChatViewModel,
    onNavigateToFloor: (Record) -> Unit,
    onDismiss: () -> Unit,
    /** 能给最新一楼配图时给；空状态里放这个按钮当下一步。 */
    onIllustrate: (() -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val records by model.gallery.collectAsStateWithLifecycle()
    val detailSlotId by model.detailSlotId.collectAsStateWithLifecycle()
    val detailRecordId by model.detailRecordId.collectAsStateWithLifecycle()
    val items = records.sortedByDescending { it.createdAt }.map { chatId to it }

    BottomSheet(onDismiss = { model.closeDetail(); onDismiss() }, containerColor = BottomSheetDefaults.ContainerColor) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Text("本对话插图库 · ${items.size} 张", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (items.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("还没有插图", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    onIllustrate?.let { FilledTonalButton(onClick = it, modifier = Modifier.padding(top = 12.dp)) { Text("配一张图") } }
                }
            } else GalleryGrid(
                items = items,
                fileFor = { _, r -> app.illustrationFile(chatId, r.id) },
                onOpen = { _, r -> model.openDetail(r) },
                modifier = Modifier.fillMaxWidth().height(400.dp),
            )
        }
    }

    // 详情弹层与 BottomSheet 同级：Dialog 是独立窗口，叠在 sheet 之上显示。
    detailSlotId?.let { sid ->
        val versions = records.filter { it.slotId == sid }.sortedBy { it.createdAt }
        IllustrationDetail(
            chatId = chatId,
            versions = versions,
            fileFor = { app.illustrationFile(chatId, it.id) },
            onSelect = model::selectIllustration,
            onReroll = model::reroll,
            onDelete = model::deleteIllustration,
            onDeleteSlot = model::deleteSlot,
            onNavigate = { r -> model.closeDetail(); onNavigateToFloor(r) },
            onDismiss = model::closeDetail,
            initialId = detailRecordId,
            onInpaint = { record, mask, prompt, strength -> model.inpaint(record, mask, prompt, strength) },
            onAnimate = model::animate,
        )
    }
}
