package io.github.kylian1999.shutterbridge.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kylian1999.shutterbridge.R
import io.github.kylian1999.shutterbridge.geo.LinkState
import io.github.kylian1999.shutterbridge.tr

val LampGreen: Color @Composable @androidx.compose.runtime.ReadOnlyComposable get() =
    if (LocalSb.current.id == ThemeId.ORIGINAL) Color(0xFF3DDC84) else LocalSb.current.c.ok
val LampRed: Color @Composable @androidx.compose.runtime.ReadOnlyComposable get() = LocalSb.current.c.bad

enum class Lamp { CONNECTED, CONNECTING, OFFLINE }

data class Connection(val lamp: Lamp, val how: List<String>)

/** Whether the camera is connected right now, and over what: USB/Wi-Fi import, remote, Bluetooth. */
fun connectionOf(camera: CameraState, remote: RemoteState, link: LinkState): Connection {
    val how = buildList {
        if (camera is CameraState.Ready) add(tr(if (camera.viaWifi) R.string.lamp_via_wifi else R.string.lamp_via_usb))
        if (remote is RemoteState.Live) add(tr(R.string.lamp_via_live))
        // Connecting = linked over Bluetooth, waiting for the camera to take the location.
        if (link is LinkState.Connected || link is LinkState.Connecting) add(tr(R.string.lamp_via_bluetooth))
    }
    // Only what the user started counts as connecting; the Bluetooth link waits in the background.
    val connecting = camera is CameraState.Reading || camera is CameraState.WaitingForPermission ||
        remote is RemoteState.Connecting
    return Connection(
        when {
            how.isNotEmpty() -> Lamp.CONNECTED
            connecting -> Lamp.CONNECTING
            else -> Lamp.OFFLINE
        },
        how,
    )
}

/**
 * A status lamp like the one on a camera body: green when connected, red when not, and
 * blinking green while connecting.
 */
@Composable
fun ConnectionLamp(c: Connection, modifier: Modifier = Modifier) {
    val color = if (c.lamp == Lamp.OFFLINE) LampRed else LampGreen
    val blink by rememberInfiniteTransition(label = "lamp").animateFloat(
        initialValue = 1f, targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(550), RepeatMode.Reverse), label = "blink",
    )
    val alpha = if (c.lamp == Lamp.CONNECTING) blink else 1f
    Row(
        modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            // Glow
            Box(Modifier.size(18.dp).alpha(alpha * 0.35f).clip(CircleShape).background(color))
            // Lens of the lamp
            Box(
                Modifier.size(10.dp).alpha(alpha).shadow(6.dp, CircleShape, ambientColor = color, spotColor = color)
                    .clip(CircleShape).background(color),
            )
        }
        Spacer(Modifier.width(8.dp))
        Column {
            Text(
                tr(when (c.lamp) {
                    Lamp.CONNECTED -> R.string.lamp_connected
                    Lamp.CONNECTING -> R.string.lamp_connecting
                    Lamp.OFFLINE -> R.string.lamp_offline
                }),
                color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            )
            if (c.how.isNotEmpty()) Text(c.how.joinToString(" · "), color = Muted, fontSize = 11.sp)
        }
    }
}
