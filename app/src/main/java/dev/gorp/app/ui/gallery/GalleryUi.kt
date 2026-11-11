package dev.gorp.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp
import dev.gorp.app.ui.theme.Hand
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.LabelTone
import dev.gorp.app.ui.theme.LocalCraft
import dev.gorp.app.ui.theme.TagPill
import dev.gorp.app.ui.theme.TapeSpot
import dev.gorp.app.ui.theme.softShadow
import dev.gorp.app.ui.theme.tape
import dev.gorp.app.ui.theme.tilt
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gorp.app.data.image.Record
import java.io.File

/** 两个图库共用的网格：含全部版本，非选中版本标「历史版本」；[items] 为 chatId 到记录的配对。 */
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
    val craft = LocalCraft.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(140.dp),
        contentPadding = PaddingValues(16.dp, 20.dp, 16.dp, 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = modifier,
    ) {
        itemsIndexed(items, key = { _, (chatId, record) -> "$chatId:${record.id}" }) { index, (chatId, record) ->
            val file = fileFor(chatId, record)
            val press = remember { MutableInteractionSource() }
            val photo = RoundedCornerShape(6.dp)
            val caption = labelFor?.invoke(chatId, record).orEmpty()
            // 宝丽来：相纸白边、底边留宽写一行手写标题，歪 ±1.3°，顶上贴一小条胶带。
            Column(
                Modifier
                    .graphicsLayer { rotationZ = if (index % 2 == 0) -1.4f else 1.2f }
                    .pressScale(press)
                    .softShadow(photo)
                    .tape(craft.tape, TapeSpot.Center, width = 40.dp, height = 13.dp)
                    .clip(photo)
                    .background(craft.photo)
                    .clickable(interactionSource = press, indication = null) { onOpen(chatId, record) }
                    .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 4.dp),
            ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(3.dp))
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
            // 手写标题在相纸底边，不压图。
            Text(
                caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = Hand, fontSize = 13.sp),
                color = tones.faint,
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp).padding(horizontal = 2.dp, vertical = 4.dp),
            )
            }
        }
    }
}
