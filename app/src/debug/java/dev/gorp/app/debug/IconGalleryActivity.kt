package dev.gorp.app.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gorp.app.ui.theme.Glyph
import dev.gorp.app.ui.theme.GoRPTheme
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.page

/** 仅 debug 包：把整套图标连同 contentDescription 摆出来，用来验收风格是否统一。 */
class IconGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            GoRPTheme {
                val tones = LocalTones.current
                Column(Modifier.fillMaxSize().page().statusBarsPadding()) {
                    Text("图标 ${Glyph.entries.size} 个", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(5),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(Glyph.entries.toList(), key = { it.key }) { glyph ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                                    Icon(glyph.vector, contentDescription = glyph.label(), modifier = Modifier.size(28.dp))
                                }
                                Text(glyph.label(), style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
