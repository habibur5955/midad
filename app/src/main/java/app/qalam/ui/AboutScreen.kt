package app.qalam.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.R
import app.qalam.art.ArtStore
import app.qalam.pens.Desk
import app.qalam.pens.DeskStore
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Who made this, and what others may do with it. */
internal object About {
    const val MAKER = "Habib · SlashPie"
    const val LINE = "Made with Midad, an app by $MAKER"
    const val COPYRIGHT = "© 2026 Habib."
    const val SITE = "https://slashpie.com"
    const val MAIL = "info@slashpie.com"
    const val SOURCE = "https://github.com/habibur5955/midad"
    const val LICENCE = "https://www.apache.org/licenses/LICENSE-2.0"
}

private fun Context.open(intent: Intent, onHint: (String) -> Unit) {
    runCatching { startActivity(intent) }.onFailure { onHint("No app here can open that") }
}

@Composable
internal fun AboutScreen(store: ArtStore, desks: DeskStore, onDesk: (Desk) -> Unit, onHint: (String) -> Unit, onRestored: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun works(n: Int) = if (n == 1) "1 artwork" else "$n artworks"

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val out = uri?.let { runCatching { context.contentResolver.openOutputStream(it) }.getOrNull() } ?: return@rememberLauncherForActivityResult
        busy = true
        store.backUp(out, desks.text) { n -> scope.launch { busy = false; onHint(if (n == null) "Could not back up. Is there space left?" else "Backed up ${works(n)}") } }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val from = uri?.let { runCatching { context.contentResolver.openInputStream(it) }.getOrNull() } ?: return@rememberLauncherForActivityResult
        busy = true
        store.restore(from) { got ->
            scope.launch {
                busy = false
                if (got == null) return@launch onHint("That is not a Midad backup, or it is damaged")
                val (n, settings) = got
                if (settings != null) onDesk(desks.load().plus(desks.load(settings)))
                onRestored()
                onHint(if (n == 0) "Everything in that backup is already here" else "Brought back ${works(n)}")
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Panel).verticalScroll(rememberScrollState()).padding(horizontal = 40.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), Arrangement.End) { TextButton(onClose) { Text("Back to my work") } }
        Column(Modifier.widthIn(max = 560.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.ic_foreground), null, Modifier.size(112.dp).clip(RoundedCornerShape(26.dp)).background(Color(0xFFF5EAD6)))
            Text("Midad  مداد", fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            Text("Version $version. Arabic and English calligraphy.", fontSize = 14.sp, color = Muted)
            Text("Made by ${About.MAKER}", fontSize = 18.sp, color = Lavender)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ context.open(Intent(Intent.ACTION_VIEW, Uri.parse(About.SITE)), onHint) }) { Text("slashpie.com") }
                OutlinedButton({ context.open(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${About.MAIL}")).putExtra(Intent.EXTRA_SUBJECT, "Midad $version"), onHint) }) { Text(About.MAIL) }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = PanelRaised)
            Paragraph("Your work", "Everything you make with Midad is yours, for personal or paid use. Midad has no ads or accounts, works offline, and collects nothing about you.")
            Paragraph("Backup", "Artworks live only in this app. Uninstalling it deletes them, so keep a backup somewhere safe.")
            if (busy) CircularProgressIndicator(Modifier.size(32.dp))
            else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                Button({ save.launch("Midad backup ${LocalDate.now()}.zip") }) { Text("Back up all work") }
                OutlinedButton({ open.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed")) }) { Text("Restore a backup") }
            }
            Paragraph("Copyright", "${About.COPYRIGHT} Midad is free and open source under the MIT License. You can use, change and share it, as long as you keep this copyright and license notice.")
            TextButton({ context.open(Intent(Intent.ACTION_VIEW, Uri.parse(About.SOURCE)), onHint) }) { Text("Source code and license") }
            Text("Built with Kotlin, AndroidX and Jetpack Compose, used under the Apache License 2.0.", Modifier.fillMaxWidth(), fontSize = 12.sp, lineHeight = 17.sp, color = Muted)
            TextButton({ context.open(Intent(Intent.ACTION_VIEW, Uri.parse(About.LICENCE)), onHint) }) { Text("Read the Apache License") }
        }
    }
}

@Composable
private fun Paragraph(title: String, text: String) {
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        Text(text, fontSize = 14.sp, lineHeight = 20.sp, color = Muted)
    }
}
