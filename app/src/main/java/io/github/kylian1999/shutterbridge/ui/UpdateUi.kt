package io.github.kylian1999.shutterbridge.ui

import io.github.kylian1999.shutterbridge.R
import io.github.kylian1999.shutterbridge.tr
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.kylian1999.shutterbridge.data.NewRelease
import io.github.kylian1999.shutterbridge.data.UpdateCheck
import kotlinx.coroutines.launch

/** Tells about a newer version on GitHub, once, with a button to download it. */
@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val release by UpdateCheck.available.collectAsStateWithLifecycle()
    val r = release ?: return
    AlertDialog(
        onDismissRequest = UpdateCheck::dismiss,
        title = { Text(tr(R.string.update_title, r.version)) },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text(notes(r), fontSize = 14.sp)
            }
        },
        confirmButton = {
            Button(onClick = { open(context, r.apkUrl); UpdateCheck.dismiss() }) { Text(tr(R.string.update_download)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { UpdateCheck.skip(context, r.version) }) { Text(tr(R.string.update_skip)) }
                TextButton(onClick = UpdateCheck::dismiss) { Text(tr(R.string.update_later)) }
            }
        },
    )
}

/** Settings row: check now, and say what came out. */
@Composable
internal fun UpdateNowRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<NewRelease?>(null) }
    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr(R.string.update_now))
            Text(result ?: tr(R.string.update_installed, appVersion(context)), color = Muted, fontSize = 13.sp)
        }
        val f = found
        if (f != null) Button(onClick = { open(context, f.apkUrl) }) { Text(tr(R.string.update_download)) }
        else OutlinedButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                result = when (val r = UpdateCheck.check(context)) {
                    is UpdateCheck.Result.Newer -> { found = r.release; tr(R.string.update_found, r.release.version) }
                    UpdateCheck.Result.UpToDate -> tr(R.string.update_up_to_date, appVersion(context))
                    is UpdateCheck.Result.Failed -> tr(R.string.update_failed)
                }
                busy = false
            }
        }) { Text(tr(if (busy) R.string.update_checking else R.string.update_check)) }
    }
}

/** The release notes without Markdown marks, and without the download hints meant for the web page. */
private fun notes(r: NewRelease): String = r.notes.lines()
    .map { it.replace("**", "").replace("`", "").trimEnd() }
    .dropWhile { it.isBlank() || it.startsWith("Download ") }
    .takeWhile { !it.startsWith("### Check") }
    .joinToString("\n") { it.removePrefix("### ").replace(Regex("^- "), "• ") }
    .trim().ifBlank { tr(R.string.update_no_notes) }

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
