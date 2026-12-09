package io.github.kylian1999.shutterbridge.ui

import androidx.compose.foundation.clickable

import androidx.compose.foundation.background

import io.github.kylian1999.shutterbridge.trp
import io.github.kylian1999.shutterbridge.tr
import io.github.kylian1999.shutterbridge.R
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.kylian1999.shutterbridge.data.PlacedMedia
import io.github.kylian1999.shutterbridge.geo.Fix
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File

/** Data for the map: the recorded route and the imported files that have a place. */
class MapData(val fixes: List<Fix>, val media: List<PlacedMedia>) {
    /** Days with a route or photos, newest first. */
    val days: List<Long> = (fixes.map { dayKey(it.time) } + media.map { dayKey(it.time) }).distinct().sortedDescending()
    fun dayStart(day: Long): Long = (fixes.firstOrNull { dayKey(it.time) == day }?.time
        ?: media.first { dayKey(it.time) == day }.time)
}

/** Route recording on or off, asking for location access when needed. */
@Composable
private fun RouteSwitch(vm: AppViewModel) {
    val context = LocalContext.current
    val running by io.github.kylian1999.shutterbridge.geo.LocationService.running.collectAsStateWithLifecycle()
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[android.Manifest.permission.ACCESS_FINE_LOCATION] == true || r[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true) vm.setTracking(true)
    }
    androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr(if (running) R.string.map_route_on else R.string.map_route_off), color = if (running) Accent else Muted, fontSize = 13.sp)
        androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 8.dp))
        androidx.compose.material3.Switch(checked = running, onCheckedChange = { on ->
            if (!on) vm.setTracking(false)
            else if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) vm.setTracking(true)
            else ask.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION,
                android.Manifest.permission.POST_NOTIFICATIONS))
        })
    }
}

@Composable
fun MapScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val data by vm.mapData.collectAsStateWithLifecycle()
    var day by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { vm.loadMap() }

    Column(Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, top = 20.dp, end = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr(R.string.map_title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            RouteSwitch(vm)
        }
        val d = data
        if (d == null || d.days.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (d == null) tr(R.string.loading) else
                        tr(R.string.map_empty),
                    color = Muted,
                )
            }
            return@Column
        }
        val selected = day?.takeIf { it in d.days } ?: d.days.first()
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            d.days.forEach { k ->
                FilterChip(selected = k == selected, onClick = { day = k }, label = { Text(dayLabel(d.dayStart(k))) })
            }
        }
        val fixes = remember(d, selected) { d.fixes.filter { dayKey(it.time) == selected } }
        val media = remember(d, selected) { d.media.filter { dayKey(it.time) == selected } }
        Text(
            tr(R.string.map_points, trp(R.plurals.map_shots, media.size), fixes.size),
            color = Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 8.dp),
        )
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
            OsmMap(fixes, media, Modifier.fillMaxSize().clipToBounds()) { m -> open(context, m) }
            // Required by OpenStreetMap: credit the map data on the map itself.
            Text(
                tr(R.string.map_attribution), fontSize = 11.sp, color = androidx.compose.ui.graphics.Color(0xFF333333),
                modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd)
                    .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f))
                    .clickable { openUrl(context, "https://www.openstreetmap.org/copyright") }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun OsmMap(fixes: List<Fix>, media: List<PlacedMedia>, modifier: Modifier, onTap: (PlacedMedia) -> Unit) {
    val context = LocalContext.current
    val routeColor = Accent.toArgb()
    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = context.packageName // OpenStreetMap asks apps to identify themselves
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            maxZoomLevel = 19.0
            minZoomLevel = 3.0
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(7.0)
            controller.setCenter(GeoPoint(52.1, 5.3))
        }
    }
    DisposableEffect(map) {
        map.onResume()
        onDispose { map.onPause(); map.onDetach() }
    }
    val thumbs = remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    LaunchedEffect(media) {
        val loaded = withContext(Dispatchers.IO) {
            media.associate { m -> m.uri to markerBitmap(context, m) }.filterValues { it != null }.mapValues { it.value!! }
        }
        thumbs.value = loaded
    }

    AndroidView(factory = { map }, modifier = modifier, update = { view ->
        view.overlays.clear()
        if (fixes.size >= 2) view.overlays.add(Polyline(view).apply {
            setPoints(fixes.map { GeoPoint(it.lat, it.lon) })
            outlinePaint.color = routeColor
            outlinePaint.strokeWidth = 10f
            outlinePaint.strokeCap = Paint.Cap.ROUND
        })
        media.forEach { m ->
            view.overlays.add(Marker(view).apply {
                position = GeoPoint(m.lat, m.lon)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                thumbs.value[m.uri]?.let { icon = BitmapDrawable(view.resources, it) }
                title = "${m.name} · ${formatTime(m.time)}"
                setOnMarkerClickListener { _, _ -> onTap(m); true }
            })
        }
        val points = fixes.map { GeoPoint(it.lat, it.lon) } + media.map { GeoPoint(it.lat, it.lon) }
        val key = points.hashCode()
        if (points.isNotEmpty() && view.tag != key) {
            view.tag = key
            view.post {
                val box = BoundingBox.fromGeoPointsSafe(points)
                // A route of a few metres (phone lying still) would zoom in past the last tile level.
                if (points.size == 1 || (box.latitudeSpan < 0.002 && box.longitudeSpanWithDateLine < 0.003)) {
                    view.controller.setZoom(17.0); view.controller.setCenter(box.centerWithDateLine)
                } else {
                    view.zoomToBoundingBox(box.increaseByScale(1.3f), false, 48)
                    if (view.zoomLevelDouble > 17.0) view.controller.setZoom(17.0)
                }
            }
        }
        view.invalidate()
    })
}

/** A small rounded photo with a white border, for the map marker. */
private fun markerBitmap(context: Context, m: PlacedMedia): Bitmap? = runCatching {
    val px = (56 * context.resources.displayMetrics.density).toInt()
    val thumb = context.contentResolver.loadThumbnail(Uri.parse(m.uri), Size(px * 2, px * 2), null)
    val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val r = px * 0.18f
    val border = px * 0.06f
    c.drawRoundRect(RectF(0f, 0f, px.toFloat(), px.toFloat()), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE })
    val side = minOf(thumb.width, thumb.height)
    val src = android.graphics.Rect((thumb.width - side) / 2, (thumb.height - side) / 2, (thumb.width + side) / 2, (thumb.height + side) / 2)
    val dst = RectF(border, border, px - border, px - border)
    c.save()
    c.clipPath(android.graphics.Path().apply { addRoundRect(dst, r * 0.7f, r * 0.7f, android.graphics.Path.Direction.CW) })
    c.drawBitmap(thumb, src, dst, Paint(Paint.FILTER_BITMAP_FLAG))
    c.restore()
    if (m.video) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        val cx = px / 2f; val cy = px / 2f; val s = px * 0.14f
        c.drawCircle(cx, cy, s * 1.6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88000000.toInt() })
        c.drawPath(android.graphics.Path().apply {
            moveTo(cx - s * 0.6f, cy - s); lineTo(cx + s, cy); lineTo(cx - s * 0.6f, cy + s); close()
        }, p)
    }
    out
}.getOrNull()

private fun open(context: Context, m: PlacedMedia) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(m.uri), if (m.video) "video/*" else "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
