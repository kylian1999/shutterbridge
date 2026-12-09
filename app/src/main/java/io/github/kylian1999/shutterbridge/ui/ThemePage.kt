package io.github.kylian1999.shutterbridge.ui

import io.github.kylian1999.shutterbridge.R
import io.github.kylian1999.shutterbridge.tr
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Pick how the app looks: seven themes shown by a picture of their home screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemePage(vm: AppViewModel, onBack: () -> Unit) {
    val s by vm.settings.state.collectAsStateWithLifecycle()
    val current = ThemeId.of(s.theme)
    Page(tr(R.string.theme_title), onBack) {
        Text(tr(R.string.theme_intro), color = Muted, fontSize = 14.sp)
        if (current == ThemeId.ORIGINAL) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr(R.string.theme_accent), fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OriginalAccents.forEachIndexed { n, color ->
                        val chosen = n == s.accent
                        Box(
                            Modifier.size(44.dp).clip(CircleShape)
                                .border(if (chosen) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                .padding(if (chosen) 6.dp else 0.dp).clip(CircleShape).background(color)
                                .semantics { selected = chosen; contentDescription = tr(R.string.theme_accent) + " ${n + 1}" }
                                .clickable(role = Role.RadioButton) { vm.settings.update { it.copy(accent = n) } },
                            contentAlignment = Alignment.Center,
                        ) { if (chosen) Icon(Icons.Outlined.Check, null, tint = Color(0xFF1A0E05), modifier = Modifier.size(20.dp)) }
                    }
                }
            }
        }
        ThemeId.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { id ->
                    ThemeCard(id, id == current, Modifier.weight(1f)) { vm.settings.update { it.copy(theme = id.key) } }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ThemeCard(id: ThemeId, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.clip(shape)
            .border(if (chosen) 2.5.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, shape)
            .semantics { selected = chosen }
            .clickable(role = Role.RadioButton, onClick = onClick).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Image(
            painterResource(id.preview), null,
            Modifier.fillMaxWidth().aspectRatio(300f / 650f).clip(RoundedCornerShape(12.dp)),
            contentScale = ContentScale.Crop,
        )
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(id.title), fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (chosen) Icon(Icons.Filled.CheckCircle, tr(R.string.theme_in_use), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Text(tr(id.sub), color = Muted, fontSize = 12.sp, lineHeight = 15.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 0.dp).padding(bottom = 4.dp))
    }
}
