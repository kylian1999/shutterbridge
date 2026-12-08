package nl.zvcompanion.ui

import android.content.Intent
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothConnected
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SettingsRemote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nl.zvcompanion.data.LastStatus
import nl.zvcompanion.data.StatusStore
import nl.zvcompanion.geo.CameraLink
import nl.zvcompanion.geo.LinkState
import nl.zvcompanion.geo.LocationService
import java.util.Calendar

/** The overview: the camera, the location link, quick actions and the latest imports. */
@Composable
fun HomeScreen(vm: AppViewModel, onNavigate: (Int) -> Unit) {
    val context = LocalContext.current
    val status by StatusStore.state(context).collectAsStateWithLifecycle()
    val camera by vm.cameraState.collectAsStateWithLifecycle()
    val remote by vm.remote.state.collectAsStateWithLifecycle()
    val overview by vm.overview.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadOverview() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ZV COMPANION", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text(greeting(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            }
            IconButton(onClick = { onNavigate(TAB_SETTINGS) }) { Icon(Icons.Outlined.Settings, "Instellingen") }
        }

        val live = when {
            camera is CameraState.Ready -> "Nu verbonden via ${if ((camera as CameraState.Ready).viaWifi) "wifi" else "USB"}"
            remote is RemoteState.Live -> "Nu live via wifi"
            else -> null
        }
        CameraHero(status ?: LastStatus(), live) { onNavigate(TAB_IMPORT) }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val newCount = (camera as? CameraState.Ready)?.let { vm.newFiles().size }
            QuickAction(Icons.Outlined.Download, "Importeren", newCount?.let { "$it nieuw" } ?: "USB of wifi", Modifier.weight(1f)) { onNavigate(TAB_IMPORT) }
            QuickAction(Icons.Outlined.SettingsRemote, "Bediening", if (remote is RemoteState.Live) "Live" else "Livebeeld", Modifier.weight(1f)) { onNavigate(TAB_REMOTE) }
            QuickAction(Icons.Outlined.Map, "Kaart", "${overview.placedCount} plekken", Modifier.weight(1f)) { onNavigate(TAB_MAP) }
        }

        LocationCard(vm, overview) { onNavigate(TAB_LOCATION) }

        if (overview.recent.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("Laatst geïmporteerd", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text("${overview.importedCount} in totaal", color = Muted, fontSize = 13.sp)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(overview.recent, key = { it.uri }) { RecentTile(it) }
                }
            }
        }
    }
}

@Composable
private fun CameraHero(s: LastStatus, live: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF3A2414), Color(0xFF1B1C20), Color(0xFF16171A))))
            .clickable(onClick = onClick).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.PhotoCamera, null, tint = Accent, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(s.model.ifBlank { "Je camera" }, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (live != null) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Ok))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(live ?: seen(s), color = if (live != null) Ok else Muted, fontSize = 13.sp)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Gauge("Accu", s.battery?.let { "$it%" } ?: "--", s.battery?.let { it / 100f },
                if ((s.battery ?: 100) <= 20) Color(0xFFFF5A4D) else Ok, Modifier.weight(1f))
            val used = if (s.freeBytes != null && s.capacityBytes != null && s.capacityBytes > 0)
                1f - s.freeBytes.toFloat() / s.capacityBytes else null
            Gauge("Kaart", s.freeBytes?.let { "${formatBytes(it)} vrij" } ?: "--", used, Accent, Modifier.weight(1f),
                s.capacityBytes?.let { "van ${formatBytes(it)}" } ?: s.shotsLeft?.let { "$it foto's over" })
        }
    }
}

@Composable
private fun Gauge(label: String, value: String, fraction: Float?, color: Color, modifier: Modifier, sub: String? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label.uppercase(), color = Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        LinearProgressIndicator(
            progress = { fraction ?: 0f },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = color, trackColor = Color.White.copy(alpha = 0.08f), strokeCap = StrokeCap.Round,
            drawStopIndicator = {},
        )
        if (sub != null) Text(sub, color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun QuickAction(icon: ImageVector, title: String, sub: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Accent.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Accent)
        }
        Column {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(sub, color = Muted, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun LocationCard(vm: AppViewModel, overview: Overview, onOpen: () -> Unit) {
    val s by vm.settings.state.collectAsStateWithLifecycle()
    val running by LocationService.running.collectAsStateWithLifecycle()
    val link by CameraLink.state.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onOpen).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Route, null, tint = if (running) Accent else Muted)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (running) "Route wordt bijgehouden" else "Route staat uit", fontWeight = FontWeight.SemiBold)
                Text(
                    if (overview.todayPoints > 0) "Vandaag ${formatKm(overview.todayMeters)} · ${overview.todayPoints} punten"
                    else "Vandaag nog geen route", color = Muted, fontSize = 13.sp,
                )
            }
            Switch(checked = running, onCheckedChange = { vm.setTracking(it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val connected = link is LinkState.Connected
            Icon(if (connected) Icons.Outlined.BluetoothConnected else Icons.Outlined.Bluetooth, null, tint = if (connected) Ok else Muted)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Locatie naar de camera", fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        s.bleAddress.isBlank() -> "Nog niet gekoppeld · tik om te koppelen"
                        !s.locationToCamera -> "Staat uit"
                        link is LinkState.Connected -> "Verbonden met ${s.bleName.ifBlank { "camera" }}"
                        link is LinkState.Waiting -> "Wacht tot de camera aangaat"
                        link is LinkState.Problem -> (link as LinkState.Problem).message
                        else -> "Start met de route"
                    },
                    color = Muted, fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun RecentTile(item: RecentMedia) {
    val context = LocalContext.current
    val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(Uri.parse(item.uri), Size(320, 320), null).asImageBitmap() }.getOrNull()
        }
    }
    Box(
        Modifier.size(96.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(item.uri), item.mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            },
    ) {
        thumb?.let { Image(it, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (item.mime.startsWith("video")) Icon(Icons.Outlined.PlayArrow, null, tint = Color.White,
            modifier = Modifier.align(Alignment.Center).size(30.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f)))
    }
}

private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Goedemorgen"
    in 12..17 -> "Goedemiddag"
    in 18..23 -> "Goedenavond"
    else -> "Goedenacht"
}

private fun seen(s: LastStatus): String =
    if (s.time == 0L) "Sluit je camera aan om te beginnen"
    else "Laatst gezien ${dayLabel(s.time).lowercase()} om ${formatTime(s.time)}" +
        if (s.via.isNotBlank()) " via ${s.via}" else ""

private fun formatKm(m: Double): String =
    if (m < 1000) "${m.toInt()} m" else String.format(java.util.Locale.forLanguageTag("nl-NL"), "%.1f km", m / 1000)
