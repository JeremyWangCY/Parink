package dev.gorp.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gorp.app.data.image.Record
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.pressScale
import java.io.File

/**
 * 两个图库共用的网格：含全部版本，非选中版本标「历史版本」；[items] 为 chatId 到记录的配对。
 * 缩略图直接放在页上（圆角 12），标题在图下面一行辅助字；不做相纸框、不倾斜、不贴胶带。
 */
@Composable
fun GalleryGrid(
    items: List<Pair<String, Record>>,
    fileFor: (String, Record) -> File,
    onOpen: (String, Record) -> Unit,
    labelFor: ((String, Record) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tones = LocalTones.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(140.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier,
    ) {
        items(items, key = { (chatId, record) -> "$chatId:${record.id}" }) { (chatId, record) ->
            val file = fileFor(chatId, record)
            val press = remember { MutableInteractionSource() }
            val caption = labelFor?.invoke(chatId, record).orEmpty()
            Column(
                Modifier
                    .pressScale(press)
                    .clip(Radius.md)
                    .clickable(interactionSource = press, indication = null) { onOpen(chatId, record) },
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .aspectRatio(1f),
                ) {
                    if (file.exists()) {
                        coil.compose.AsyncImage(
                            model = coil.request.ImageRequest.Builder(context).data(file)
                                .memoryCacheKey("${record.id}:${record.createdAt}").diskCacheKey("${record.id}:${record.createdAt}").build(),
                            contentDescription = record.prompt,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (!record.selected) {
                        Text(
                            "历史版本", color = Color.White, style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (caption.isNotEmpty()) Text(
                    caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall, color = tones.faint,
                    modifier = Modifier.fillMaxWidth().padding(start = 2.dp, top = 4.dp),
                )
            }
        }
    }
}
