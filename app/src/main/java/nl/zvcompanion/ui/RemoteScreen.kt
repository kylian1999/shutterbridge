package nl.zvcompanion.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.SettingsRemote
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.zvcompanion.camera.CameraProp
import nl.zvcompanion.camera.SonyProps

private val DIALS = listOf(
    SonyProps.EXPOSURE_MODE, SonyProps.F_NUMBER, SonyProps.SHUTTER, SonyProps.ISO,
    SonyProps.EXPOSURE_BIAS, SonyProps.WHITE_BALANCE, SonyProps.FOCUS_MODE,
)
private val Rec = Color(0xFFFF4D4D)

@Composable
fun RemoteScreen(vm: AppViewModel) {
    val state by vm.remote.state.collectAsStateWithLifecycle()
    when (val s = state) {
        RemoteState.Off -> RemoteIntro(vm, null)
        is RemoteState.Failed -> RemoteIntro(vm, s.message)
        RemoteState.Connecting -> Column(
            Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text("Verbinden met de camera…")
            Spacer(Modifier.height(8.dp))
            Text("Sta de verbinding toe als Android erom vraagt.", color = Muted, fontSize = 13.sp)
        }
        is RemoteState.Live -> RemoteLive(vm, s)
    }
}

@Composable
private fun RemoteIntro(vm: AppViewModel, error: String?) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Bediening", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Box(
            Modifier.fillMaxWidth().aspectRatio(3f / 2f).clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconBadge(Icons.Outlined.SettingsRemote, Accent)
                Spacer(Modifier.height(12.dp))
                Text("Livebeeld verschijnt hier", color = Muted)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Camera bedienen via wifi", style = MaterialTheme.typography.titleMedium)
                Step(1, "Op de camera: MENU → Netwerk → Smartphone Connect. De camera zet zijn wifi aan.")
                Step(2, "Tik op Verbinden. De app gebruikt dezelfde netwerknaam en hetzelfde wachtwoord als bij importeren via wifi.")
                Step(3, "Je ziet het livebeeld, stelt diafragma, sluitertijd, ISO en meer in, en maakt foto's of filmt.")
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                Button(onClick = vm.remote::connect, modifier = Modifier.fillMaxWidth()) { Text("Verbinden") }
            }
        }
    }
}

@Composable
private fun RemoteLive(vm: AppViewModel, s: RemoteState.Live) {
    val frame by vm.remote.frame.collectAsStateWithLifecycle()
    val busy by vm.remote.busy.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableIntStateOf(SonyProps.F_NUMBER) }
    val available = DIALS.filter { s.props.containsKey(it) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val viewer: @Composable (Modifier) -> Unit = { m -> LiveView(frame, s, m) }
        val controls: @Composable (Modifier) -> Unit = { m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SettingTiles(available, s.props, selected) { selected = it }
                s.props[selected]?.let { Dial(it) { v -> vm.remote.setProp(selected, v) } }
                Spacer(Modifier.weight(1f))
                ShutterRow(s.recording, busy, onPhoto = vm.remote::takePhoto, onMovie = vm.remote::toggleMovie)
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                viewer(Modifier.weight(1.4f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Header(vm, s)
                    controls(Modifier.weight(1f))
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Header(vm, s)
                viewer(Modifier.fillMaxWidth().aspectRatio(3f / 2f))
                controls(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Header(vm: AppViewModel, s: RemoteState.Live) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.model, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Ok))
                Spacer(Modifier.width(6.dp))
                Text("Live via wifi" + if (s.fps > 0) " · ${"%.0f".format(s.fps)} bps" else "", color = Muted, fontSize = 13.sp)
            }
        }
        IconButton(onClick = vm.remote::disconnect) { Icon(Icons.Outlined.LinkOff, "Verbreken") }
    }
}

@Composable
private fun LiveView(frame: androidx.compose.ui.graphics.ImageBitmap?, s: RemoteState.Live, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(20.dp)).background(Color.Black)) {
        if (frame != null) Image(frame, "Livebeeld", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else CircularProgressIndicator(Modifier.align(Alignment.Center))
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            s.props[SonyProps.EXPOSURE_MODE]?.let { Pill(SonyProps.format(it.code, it.value)) }
            Spacer(Modifier.weight(1f))
            if (s.recording) Pill("● REC", Rec)
            s.props[SonyProps.BATTERY]?.value?.takeIf { it in 0..100 }?.let { Spacer(Modifier.width(6.dp)); Pill("$it%") }
            s.props[SonyProps.SHOTS_LEFT]?.value?.takeIf { it in 1..999_999 }?.let { Spacer(Modifier.width(6.dp)); Pill("$it") }
        }
        // Exposure readout along the bottom, like the camera's own screen.
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            listOf(SonyProps.SHUTTER, SonyProps.F_NUMBER, SonyProps.EXPOSURE_BIAS, SonyProps.ISO).forEach { code ->
                s.props[code]?.let {
                    Text((if (code == SonyProps.ISO) "ISO " else "") + SonyProps.format(code, it.value),
                        color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun Pill(text: String, color: Color = Color.White) {
    Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(50)) {
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
private fun SettingTiles(codes: List<Int>, props: Map<Int, CameraProp>, selected: Int, onSelect: (Int) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(codes) { _, code ->
            val p = props[code] ?: return@itemsIndexed
            val isSel = code == selected
            val bg by animateColorAsState(if (isSel) Accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainerHigh, label = "tile")
            Column(
                Modifier.clip(RoundedCornerShape(16.dp)).background(bg)
                    .then(if (isSel) Modifier.border(1.5.dp, Accent, RoundedCornerShape(16.dp)) else Modifier)
                    .clickable { onSelect(code) }.padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(SonyProps.label(code), color = if (isSel) Accent else Muted, fontSize = 11.sp)
                Text(SonyProps.format(code, p.value), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    color = if (p.canChange) MaterialTheme.colorScheme.onSurface else Muted)
            }
        }
    }
}

/** A row of the values a setting can take, centred on the current one, like a camera dial. */
@Composable
private fun Dial(prop: CameraProp, onSet: (Long) -> Unit) {
    val values = remember(prop.choices, prop.range, prop.step) {
        when {
            prop.choices.isNotEmpty() -> prop.choices
            prop.range != null && (prop.range.last - prop.range.first) / prop.step <= 400 ->
                (prop.range.first..prop.range.last step prop.step).toList()
            else -> emptyList()
        }
    }
    if (!prop.canChange || values.isEmpty()) {
        Text(
            if (prop.code == SonyProps.EXPOSURE_MODE) "De opnamestand verander je op de camera."
            else "Kan nu alleen op de camera worden ingesteld (hangt af van de opnamestand).",
            color = Muted, fontSize = 13.sp,
        )
        return
    }
    val index = values.indexOf(prop.value).coerceAtLeast(0)
    val list = rememberLazyListState()
    LaunchedEffect(prop.code, index) { list.animateScrollToItem((index - 2).coerceAtLeast(0)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { values.getOrNull(index - 1)?.let(onSet) }, enabled = index > 0) {
            Icon(Icons.Outlined.ChevronLeft, "Lager")
        }
        LazyRow(Modifier.weight(1f), state = list, contentPadding = PaddingValues(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(values) { i, v ->
                val current = i == index
                Text(
                    SonyProps.format(prop.code, v),
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                        .background(if (current) Accent else MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { onSet(v) }.padding(horizontal = 12.dp, vertical = 8.dp),
                    color = if (current) Color.Black else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
        IconButton(onClick = { values.getOrNull(index + 1)?.let(onSet) }, enabled = index < values.size - 1) {
            Icon(Icons.Outlined.ChevronRight, "Hoger")
        }
    }
}

@Composable
private fun ShutterRow(recording: Boolean, busy: Boolean, onPhoto: () -> Unit, onMovie: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        // Movie
        Box(
            Modifier.size(60.dp).clip(CircleShape).border(BorderStroke(3.dp, Color.White.copy(alpha = 0.8f)), CircleShape)
                .clickable(onClick = onMovie),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(if (recording) 22.dp else 28.dp).clip(if (recording) RoundedCornerShape(5.dp) else CircleShape).background(Rec))
        }
        // Photo
        Box(
            Modifier.size(84.dp).clip(CircleShape).border(BorderStroke(4.dp, Color.White), CircleShape).padding(8.dp)
                .clip(CircleShape).background(if (busy) Accent else Color.White).clickable(enabled = !busy, onClick = onPhoto),
        )
        Spacer(Modifier.size(60.dp))
    }
}
