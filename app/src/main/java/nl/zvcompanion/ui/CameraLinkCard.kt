package nl.zvcompanion.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothConnected
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.zvcompanion.geo.CameraLink
import nl.zvcompanion.geo.CameraPairing
import nl.zvcompanion.geo.LinkState

/** Pairing and the switch for sending the phone's location to the camera over Bluetooth. */
@Composable
fun CameraLinkCard(vm: AppViewModel) {
    val s by vm.settings.state.collectAsStateWithLifecycle()
    val pairing by vm.pairing.state.collectAsStateWithLifecycle()
    val link by CameraLink.state.collectAsStateWithLifecycle()
    var denied by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<() -> Unit>({}) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        denied = result.values.any { !it }
        if (!denied) action()
    }
    fun withPermissions(then: () -> Unit) {
        action = then
        permissions.launch(CameraLink.permissions() + arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS,
        ))
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(if (link is LinkState.Connected) Icons.Outlined.BluetoothConnected else Icons.Outlined.Bluetooth, Accent)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Locatie naar de camera", style = MaterialTheme.typography.titleMedium)
                    Text("Via Bluetooth, zoals Sony's eigen app", color = Muted, fontSize = 13.sp)
                }
            }

            if (s.bleAddress.isBlank()) {
                Text(
                    "Je telefoon stuurt dan steeds je positie en de tijd naar de camera. Die zet de locatie zelf " +
                        "in elke foto en video, ook in RAW, en houdt zijn klok en tijdzone gelijk.",
                    color = Muted, fontSize = 14.sp,
                )
                Step(1, "Op de camera: MENU → Netwerk → Bluetooth-instellingen → Bluetooth-functie: Aan.")
                Step(2, "Zet in hetzelfde menu Locatie-info koppelen aan, en kies dan Koppelen.")
                Step(3, "Tik hieronder op Camera zoeken, kies je camera en bevestig op de camera.")
                PairingArea(vm, pairing, onSearch = { withPermissions { vm.pairing.search() } })
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Locatie en tijd sturen naar ${s.bleName.ifBlank { "camera" }}")
                        Text(linkText(link, s.locationToCamera), color = Muted, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = s.locationToCamera, onCheckedChange = { on ->
                        if (on) withPermissions { vm.setLocationToCamera(true) } else vm.setLocationToCamera(false)
                    })
                }
                if (s.locationToCamera) Text(
                    "Werkt op de achtergrond zolang de route wordt bijgehouden. Staat de camera uit, " +
                        "dan maakt je telefoon vanzelf weer verbinding zodra je hem aanzet.",
                    color = Muted, fontSize = 13.sp,
                )
                HorizontalDivider()
                TextButton(onClick = vm::forgetCamera) { Text("Camera ontkoppelen") }
            }
            if (denied) Text(
                "Zonder toestemming voor Bluetooth en locatie kan de app de camera niet vinden.",
                color = MaterialTheme.colorScheme.error, fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun PairingArea(vm: AppViewModel, state: CameraPairing.State, onSearch: () -> Unit) {
    when (state) {
        CameraPairing.State.Idle -> Button(onClick = onSearch, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Bluetooth, null); Spacer(Modifier.width(8.dp)); Text("Camera zoeken")
        }
        is CameraPairing.State.Searching -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(if (state.found.isEmpty()) "Zoeken…" else "Tik op je camera:", fontSize = 14.sp)
            }
            state.found.forEach { cam ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.pairCamera(cam) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.PhotoCamera, null, tint = Accent)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(cam.name)
                        Text(if (cam.pairingMode) "Klaar om te koppelen" else cam.address, color = Muted, fontSize = 12.sp)
                    }
                }
            }
            TextButton(onClick = vm.pairing::reset) { Text("Stoppen") }
        }
        is CameraPairing.State.Pairing -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text("Koppelen met ${state.camera.name}… Bevestig op de camera of telefoon als die erom vraagt.", fontSize = 14.sp)
        }
        is CameraPairing.State.Paired -> Text("Gekoppeld met ${state.camera.name}", color = Accent)
        is CameraPairing.State.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(state.message, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
            OutlinedButton(onClick = onSearch) { Text("Opnieuw zoeken") }
        }
    }
}

private fun linkText(link: LinkState, on: Boolean): String = when {
    !on -> "Staat uit"
    else -> when (link) {
        LinkState.Off -> "Start zodra de route wordt bijgehouden"
        LinkState.Waiting -> "Wacht op de camera (zet hem aan)"
        LinkState.Connecting -> "Verbinden…"
        is LinkState.Connected -> when {
            link.linkOnCamera == false -> "Verbonden, maar Locatie-info koppelen staat uit op de camera"
            link.lastSent > 0 -> "Verbonden · laatste locatie om ${formatTime(link.lastSent)} (${link.sent}×)"
            else -> "Verbonden · wacht op GPS"
        }
        is LinkState.Problem -> link.message
    }
}
