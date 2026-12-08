package nl.zvcompanion.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.zvcompanion.geo.LocationService
import nl.zvcompanion.transfer.Importer

// ---------- Import progress ----------

@Composable
fun ImportDialog(vm: AppViewModel) {
    val state by vm.importState.collectAsStateWithLifecycle()
    when (val s = state) {
        ImportState.Idle -> Unit
        is ImportState.Running -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text("Importeren…") },
            text = {
                val p = s.progress
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (p == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        Text("${p.index + 1} van ${p.total} · ${p.fileName}")
                        LinearProgressIndicator(
                            progress = { (p.bytesDone.toFloat() / p.bytesTotal).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val speed = if (p.bytesPerSecond > 0) " · ${formatBytes(p.bytesPerSecond.toLong())}/s" else ""
                        val left = if (p.bytesPerSecond > 0)
                            " · nog ${formatDuration(((p.bytesTotal - p.bytesDone) / p.bytesPerSecond).toLong())}" else ""
                        Text("${formatBytes(p.bytesDone)} van ${formatBytes(p.bytesTotal)}$speed$left", color = Muted, fontSize = 13.sp)
                    }
                    Text("Houd de camera aangesloten. Het scherm blijft aan tijdens het importeren.", color = Muted, fontSize = 12.sp)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = vm::cancelImport) { Text("Stoppen") } },
        )
        is ImportState.Done -> AlertDialog(
            onDismissRequest = vm::dismissImportResult,
            title = { Text(if (s.result.cancelled) "Gestopt" else "Klaar") },
            text = {
                val r = s.result
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${r.imported} ${if (r.imported == 1) "bestand" else "bestanden"} geïmporteerd")
                    val settings by vm.settings.state.collectAsStateWithLifecycle()
                    if (settings.geotag) Text("${r.withLocation} met locatie", color = Muted)
                    Text("Te vinden in je galerij, map ${Importer.PHOTO_FOLDER.substringAfter('/')}. " +
                        "RAW-bestanden staan in ${Importer.RAW_FOLDER}.", color = Muted, fontSize = 13.sp)
                    if (r.failed.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Niet gelukt (${r.failed.size}):", color = MaterialTheme.colorScheme.error)
                        r.failed.take(5).forEach { Text(it, fontSize = 12.sp, color = Muted) }
                        if (r.failed.size > 5) Text("…en ${r.failed.size - 5} meer", fontSize = 12.sp, color = Muted)
                    }
                }
            },
            confirmButton = { Button(onClick = vm::dismissImportResult) { Text("OK") } },
        )
    }
}

// ---------- Location ----------

@Composable
fun LocationScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val running by LocationService.running.collectAsStateWithLifecycle()
    val last by LocationService.lastFix.collectAsStateWithLifecycle()
    val points by vm.trackPoints.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }

    LaunchedEffect(last) { vm.refreshTrackCount() }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true || result[Manifest.permission.ACCESS_COARSE_LOCATION] == true) {
            denied = false
            vm.setTracking(true)
        } else {
            denied = true
        }
    }

    fun turnOn() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) vm.setTracking(true)
        else permissions.launch(arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        ))
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Locatie", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)

        Card(colors = CardDefaults.cardColors(
            containerColor = if (running) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
        )) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (running) Icons.Outlined.LocationOn else Icons.Outlined.LocationOff, null,
                        tint = if (running) Accent else Muted,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (running) "Route wordt bijgehouden" else "Route bijhouden staat uit",
                            style = MaterialTheme.typography.titleMedium)
                        Text(
                            last?.let { "Laatste punt om ${formatTime(it.time)} · ±${it.accuracy.toInt()} m" }
                                ?: if (running) "Wachten op GPS…" else "Zet aan voordat je gaat filmen",
                            color = Muted, fontSize = 13.sp,
                        )
                    }
                    Switch(checked = running, onCheckedChange = { if (it) turnOn() else vm.setTracking(false) })
                }
            }
        }
        CameraLinkCard(vm)

        if (denied) Text(
            "Zonder toestemming voor locatie kan de app je route niet bijhouden. " +
                "Je kunt dit aanzetten in de Android-instellingen van de app.",
            color = MaterialTheme.colorScheme.error, fontSize = 13.sp,
        )

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Hoe werkt het?", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Terwijl je fotografeert of filmt, slaat je telefoon elke 30 seconden je positie op. " +
                        "Bij het importeren zoekt de app per foto en video op waar je op dat moment was " +
                        "en zet die locatie in het bestand.",
                    color = Muted, fontSize = 14.sp,
                )
                Text(
                    "Foto's (JPG) krijgen GPS in de EXIF, video's (MP4) dezelfde locatie-tag als telefoonvideo's, " +
                        "en RAW-bestanden een .xmp-bestand ernaast voor Lightroom.",
                    color = Muted, fontSize = 14.sp,
                )
                Text(
                    "De tijdzone volgt je locatie op de route; zonder route geldt Nederlandse tijd. " +
                        "De tijdzone-instelling van de camera maakt dus niet uit, alleen de klok moet kloppen. " +
                        "Loopt die niet gelijk, corrigeer dat bij Instellingen.",
                    color = Muted, fontSize = 14.sp,
                )
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Opgeslagen route", style = MaterialTheme.typography.titleMedium)
                    Text("$points punten · de laatste 90 dagen", color = Muted, fontSize = 13.sp)
                }
                OutlinedButton(onClick = { confirmClear = true }, enabled = points > 0) { Text("Wissen") }
            }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Route wissen?") },
        text = { Text("Bestanden die je hierna importeert van eerdere momenten krijgen dan geen locatie meer.") },
        confirmButton = { Button(onClick = { vm.clearTrack(); confirmClear = false }) { Text("Wissen") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuleren") } },
    )
}

// ---------- Settings ----------

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val s by vm.settings.state.collectAsStateWithLifecycle()
    var confirmReset by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Instellingen", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)

        Section("Importeren") {
            SwitchRow("RAW-bestanden (ARW) tonen en importeren", "Komen in ${Importer.RAW_FOLDER}", s.importRaw) { v ->
                vm.settings.update { it.copy(importRaw = v) }
            }
            HorizontalDivider()
            SwitchRow("Geïmporteerde bestanden verbergen", "Toon alleen wat nog niet op je telefoon staat", s.hideImported) { v ->
                vm.settings.update { it.copy(hideImported = v) }
            }
            HorizontalDivider()
            Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Importgeschiedenis wissen")
                    Text("Alles telt dan weer als nieuw", color = Muted, fontSize = 13.sp)
                }
                OutlinedButton(onClick = { confirmReset = true }) { Text("Wissen") }
            }
        }

        Section("Locatie toevoegen") {
            SwitchRow("Locatie in bestanden zetten", "Op basis van je opgeslagen route", s.geotag) { v ->
                vm.settings.update { it.copy(geotag = v) }
            }
            HorizontalDivider()
            Column(Modifier.padding(vertical = 12.dp)) {
                Text("Maximaal verschil met routepunt")
                Text("Hoe ver een opname van het dichtstbijzijnde punt mag liggen", color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                val options = listOf(5, 15, 30, 60)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    options.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = s.maxGapMinutes == m,
                            onClick = { vm.settings.update { it.copy(maxGapMinutes = m) } },
                            shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        ) { Text(if (m < 60) "$m min" else "1 uur") }
                    }
                }
            }
            HorizontalDivider()
            Column(Modifier.padding(vertical = 12.dp)) {
                Text("Correctie cameraklok")
                Text(
                    "Loopt de camera achter, tel er minuten bij op. Loopt hij voor, trek ze eraf. " +
                        "De tijdzone hoef je niet te corrigeren: die volgt je locatie op de route, " +
                        "en zonder route geldt Nederlandse tijd.",
                    color = Muted, fontSize = 13.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-60, -1).forEach { d ->
                        OutlinedButton(onClick = { vm.settings.update { it.copy(clockOffsetMinutes = it.clockOffsetMinutes + d) } }) {
                            Text(if (d == -60) "−1 u" else "−1")
                        }
                    }
                    Text(formatOffset(s.clockOffsetMinutes), modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    listOf(1, 60).forEach { d ->
                        OutlinedButton(onClick = { vm.settings.update { it.copy(clockOffsetMinutes = it.clockOffsetMinutes + d) } }) {
                            Text(if (d == 60) "+1 u" else "+1")
                        }
                    }
                }
                if (s.clockOffsetMinutes != 0) TextButton(onClick = { vm.settings.update { it.copy(clockOffsetMinutes = 0) } }) {
                    Text("Terug naar 0")
                }
            }
        }

        Section("Over") {
            Text("ZV Companion 0.2 · importeren via USB en wifi, bediening met livebeeld, locatie via Bluetooth", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
        }
    }

    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Importgeschiedenis wissen?") },
        text = { Text("Bestanden op je telefoon blijven staan. De app vergeet alleen wat al is overgezet.") },
        confirmButton = { Button(onClick = { vm.imported.clear(); confirmReset = false }) { Text("Wissen") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Annuleren") } },
    )
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column {
        Text(title.uppercase(), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(horizontal = 16.dp)) { content() }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, color = Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
