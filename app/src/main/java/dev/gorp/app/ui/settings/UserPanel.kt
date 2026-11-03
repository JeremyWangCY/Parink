package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp

/** 用户：照 SillyTavern 的 Persona，名字是 {{user}}，人设描述进预设的 personaDescription 位置和 {{persona}}。 */
@Composable
internal fun UserPanel(app: GoRPApp) {
    val settings = app.settings
    val userName by settings.userName.collectAsStateWithLifecycle()
    val persona by settings.persona.collectAsStateWithLifecycle()
    var name by remember(userName) { mutableStateOf(userName) }
    var description by remember(persona) { mutableStateOf(persona) }
    Column(
        Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp, 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Field("名字", name, { name = it; settings.setUserName(it) }, placeholder = "你")
        FilledField(
            value = description,
            onValueChange = { description = it; settings.setPersona(it) },
            label = { Text("人设描述") },
            placeholder = { Text("{{user}} 是……") },
            minLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
