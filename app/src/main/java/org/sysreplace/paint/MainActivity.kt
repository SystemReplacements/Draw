package org.sysreplace.paint

import android.graphics.BitmapFactory
import android.graphics.Color as AColor
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.sysreplace.common.PrefSwitch
import org.sysreplace.common.Release
import org.sysreplace.common.SRActivity
import org.sysreplace.common.SRAppTheme
import org.sysreplace.common.SettingsScreen
import org.sysreplace.common.SettingsSection
import java.text.DateFormat
import java.util.Date
import kotlin.math.max
import kotlin.math.min

/** Empty until the first public release; entries start from then on. */
private val CHANGELOG = emptyList<Release>()

class MainActivity : SRActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SRAppTheme { App() } }
    }
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    when {
        settings -> SettingsScreen("Paint", CHANGELOG, onBack = { settings = false },
            dataSummary = "Deletes all your drawings and settings") {
            SettingsSection("Drawing", "Pen pressure, gestures, where the sliders are") {
                PrefSwitch("pt_pressure", true, "Pen pressure",
                    "With a stylus, pressing harder draws thicker lines")
                PrefSwitch("pt_gestures", true, "Tap with two fingers to undo",
                    "And with three fingers to redo")
                PrefSwitch("pt_right", false, "Sliders on the right",
                    "Size and opacity on the right edge, for drawing with the left hand")
            }
        }
        openId != null -> {
            val id = openId!!
            val p by produceState(Works.open?.takeIf { it.id == id }, id) {
                if (value == null) value = withContext(Dispatchers.IO) {
                    runCatching { Works.load(ctx, id) }.getOrNull()
                }.also { Works.open = it; if (it == null) { toast(ctx, "Couldn't open the drawing"); openId = null } }
            }
            val painting = p
            if (painting == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else Editor(painting) { Works.open = null; openId = null; refresh++ }
        }
        else -> Gallery(refresh, onOpen = { openId = it }, onNew = { p -> Works.open = p; openId = p.id }, onSettings = { settings = true },
            onChanged = { refresh++ })
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun Gallery(refresh: Int, onOpen: (String) -> Unit, onNew: (Painting) -> Unit, onSettings: () -> Unit, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val works by produceState<List<Work>?>(null, refresh) { value = withContext(Dispatchers.IO) { Works.list(ctx) } }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Work?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Your drawings") }, actions = {
                IconButton(onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
            })
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("New") })
        },
    ) { pad ->
        val list = works
        when {
            list == null -> Box(Modifier.padding(pad).fillMaxSize())
            list.isEmpty() -> Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("No drawings yet. Tap New to start one.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.padding(pad).fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { it.id }) { w ->
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        Card(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menu = true }) { onOpen(w.id) }) {
                            Thumb(w)
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(w.modified)),
                                    style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                Text("${w.w} × ${w.h} · " + "${w.layers} layers",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Open") }, { menu = false; onOpen(w.id) })
                            DropdownMenuItem({ Text("Duplicate") }, { menu = false; Works.duplicate(ctx, w.id, onChanged) })
                            DropdownMenuItem({ Text("Delete") }, { menu = false; deleting = w })
                        }
                    }
                }
            }
        }
    }
    if (creating) NewDialog({ creating = false }) { w, h, paper ->
        creating = false
        // Room for a few layers and undo, or it's too big for this phone.
        val bytes = w.toLong() * h * 4
        if (bytes * 4 > Runtime.getRuntime().maxMemory() * 0.7) toast(ctx, "Too big for this phone's memory")
        else onNew(Works.create(w, h, paper, "Layer 1"))
    }
    deleting?.let { w ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this drawing?") },
            text = { Text("It's deleted for good, with all its layers.") },
            confirmButton = { TextButton({ deleting = null; Works.delete(ctx, w.id, onChanged) }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Thumb(w: Work) {
    val img by produceState<ImageBitmap?>(null, w.id, w.modified) {
        value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(w.thumb.path)?.asImageBitmap() }.getOrNull() }
    }
    // Every drawing gets the same square so the gallery lines up; the whole drawing fits inside, with empty edges
    // beside or above and below it when it isn't square.
    Box(Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

/** The size of a new drawing, and its paper. */
@Composable
private fun NewDialog(onDismiss: () -> Unit, onCreate: (Int, Int, Int) -> Unit) {
    val ctx = LocalContext.current
    val dm = ctx.resources.displayMetrics
    val sw = min(dm.widthPixels, dm.heightPixels); val sh = max(dm.widthPixels, dm.heightPixels)
    val sizes = listOf(
        Triple("Screen size", sw, sh),
        Triple("Square", 2048, 2048),
        Triple("A4 paper (200 dpi)", 1654, 2339),
        Triple("Wide (Full HD)", 1920, 1080),
        Triple("Small square", 1000, 1000),
    )
    var pick by rememberSaveable { mutableIntStateOf(0) }
    var cw by rememberSaveable { mutableStateOf("1500") }
    var ch by rememberSaveable { mutableStateOf("1500") }
    var clear by rememberSaveable { mutableStateOf(false) }
    val custom = pick == sizes.size
    val w = if (custom) cw.toIntOrNull() ?: 0 else sizes[pick].second
    val h = if (custom) ch.toIntOrNull() ?: 0 else sizes[pick].third
    val ok = w in 16..4096 && h in 16..4096
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New drawing") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                sizes.forEachIndexed { i, (name, sw2, sh2) ->
                    Row(Modifier.fillMaxWidth().clickable { pick = i }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(pick == i, { pick = i })
                        Column { Text(name); Text("$sw2 × $sh2", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { pick = sizes.size }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(custom, { pick = sizes.size }); Text("Your own size")
                }
                if (custom) Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(cw, { cw = it.filter(Char::isDigit).take(4) }, Modifier.width(96.dp), singleLine = true,
                        label = { Text("Width") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("  ×  ")
                    OutlinedTextField(ch, { ch = it.filter(Char::isDigit).take(4) }, Modifier.width(96.dp), singleLine = true,
                        label = { Text("Height") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                if (custom && !ok) Text("16 to 4096 pixels each", Modifier.padding(start = 12.dp, top = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth().clickable { clear = !clear }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(clear, { clear = it }); Text("Transparent background")
                }
            }
        },
        confirmButton = { TextButton({ onCreate(w, h, if (clear) 0 else AColor.WHITE) }, enabled = ok) { Text("Create") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
