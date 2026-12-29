package app.qalam.ui

import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.art.ArtStore
import app.qalam.art.Piece
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** All artworks, newest first. [pieces] is null until the list has been read. */
@Composable
internal fun Gallery(store: ArtStore, pieces: List<Piece>?, onNew: () -> Unit, onOpen: (Piece) -> Unit, onExport: (Piece) -> Unit, onReplay: (Piece) -> Unit, onAbout: () -> Unit, onChanged: () -> Unit) {
    var naming by remember { mutableStateOf<Piece?>(null) }
    var deleting by remember { mutableStateOf<Piece?>(null) }
    Column(Modifier.fillMaxSize().background(Panel).padding(horizontal = 40.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 20.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("مداد", fontSize = 34.sp, color = Lavender)
                Text("My work", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onAbout) { Text("About") }
                Button(onNew) { Text("New page") }
            }
        }
        if (pieces?.isEmpty() == true) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { Text("Nothing here yet. Start a new page.", fontSize = 18.sp, color = Muted) }
        }
        else LazyVerticalGrid(
            GridCells.Adaptive(270.dp), Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 40.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(pieces.orEmpty(), key = { it.id }) { p ->
                val picture by produceState<ImageBitmap?>(null, p) {
                    value = withContext(Dispatchers.IO) { store.picture(p)?.asImageBitmap() }
                }
                Column {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(1.41f).clip(RoundedCornerShape(14.dp)).background(PanelRaised)
                            .border(1.dp, PanelRaised, RoundedCornerShape(14.dp)).clickable { onOpen(p) }
                            .semantics { contentDescription = "Open ${p.name}" },
                    ) { picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(top = 6.dp)) {
                            Text(p.name, fontSize = 15.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(DateUtils.getRelativeTimeSpanString(p.modified).toString(), fontSize = 12.sp, color = Muted)
                        }
                        var open by remember { mutableStateOf(false) }
                        Box {
                            TextButton({ open = true }, Modifier.semantics { contentDescription = "More for ${p.name}" }) { Text("•••") }
                            DropdownMenu(open, { open = false }) {
                                DropdownMenuItem({ Text("Replay") }, { open = false; onReplay(p) })
                                DropdownMenuItem({ Text("Export") }, { open = false; onExport(p) })
                                DropdownMenuItem({ Text("Rename") }, { open = false; naming = p })
                                DropdownMenuItem({ Text("Duplicate") }, { open = false; store.duplicate(p, onChanged) })
                                DropdownMenuItem({ Text("Delete") }, { open = false; deleting = p })
                            }
                        }
                    }
                }
            }
        }
        Text("Midad by ${About.MAKER}", Modifier.align(Alignment.CenterHorizontally).clickable(onClick = onAbout).padding(10.dp), fontSize = 12.sp, color = Muted)
    }
    naming?.let { p ->
        var name by remember(p) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true) },
            confirmButton = {
                TextButton({ store.rename(p, name.trim(), onChanged); naming = null }, enabled = name.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton({ naming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${p.name}”?") },
            text = { Text("This removes the artwork for good.") },
            confirmButton = { TextButton({ store.delete(p, onChanged); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Keep") } },
        )
    }
}
