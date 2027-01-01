package org.sysreplace.paint

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.CallMerge
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.FormatColorFill
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LayersClear
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush as GBrush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.sysreplace.common.SRSettings
import org.sysreplace.common.tr
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import android.graphics.Color as AColor

private enum class Panel { TOOLS, BRUSH, COLOR, LAYERS, MENU }

private val BAR = 56.dp
private val SIDE = 56.dp

/**
 * The drawing screen. The controls sit where people who draw on phones expect them: the tool bar along
 * the bottom (tool, brush, color, layers, undo, redo, menu), brush size and opacity as tall sliders on
 * the left edge with the eyedropper between them, and the current tool's own options in a thin bar on top.
 */
@Composable
fun Editor(p: Painting, onExit: () -> Unit) {
    val ctx = LocalContext.current
    val st = remember { EditorState(ctx) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var viewMoved by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val view = remember(p) { CanvasView(ctx, p, st).apply { onViewChanged = { viewMoved = it } } }
    val right = SRSettings.bool("pt_right", false)

    // Saved whenever the app goes to the background.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, p) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) Works.save(ctx, p) }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val exit = { if (!saving) { saving = true; panel = null; Works.save(ctx, p) { onExit() } } }
    BackHandler { if (panel != null) panel = null else exit() }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (p.layers.size >= p.maxLayers) { toast(ctx, "No room for more layers", "Brak miejsca na kolejne warstwy"); return@rememberLauncherForActivityResult }
        st.busy = true
        Works.io.execute {
            val bmp = Works.importImage(ctx, uri, p.w, p.h)
            view.post {
                st.busy = false
                if (bmp == null) toast(ctx, "Couldn't open the picture", "Nie udało się otworzyć obrazu")
                else p.addLayer(Layer(p.newId(), LayerProps(p.nextName(!isPl())), bmp))
            }
        }
    }
    var exportTransparent by remember { mutableStateOf(false) }
    val doExport = { transparent: Boolean ->
        st.busy = true
        Works.export(ctx, p, transparent) { ok ->
            st.busy = false
            toast(ctx, if (ok) "Saved to Pictures/Paint" else "Couldn't save the picture",
                if (ok) "Zapisano w Obrazy/Paint" else "Nie udało się zapisać obrazu")
        }
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) doExport(exportTransparent) else toast(ctx, "Saving needs the storage permission", "Zapis wymaga dostępu do pamięci")
    }
    val export = { transparent: Boolean ->
        exportTransparent = transparent
        if (Build.VERSION.SDK_INT < 29 && ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else doExport(transparent)
    }

    // Where the bars cover the canvas, so fitting the picture keeps it clear of them.
    val d = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val top = WindowInsets.statusBars.getTop(d) + with(d) { 44.dp.toPx() }
    val bottom = WindowInsets.navigationBars.getBottom(d) + with(d) { BAR.toPx() }
    val side = with(d) { SIDE.toPx() + 8.dp.toPx() }
    SideEffect {
        val c = RectF(if (right) 0f else side, top.toFloat(), if (right) side else 0f, bottom.toFloat())
        if (c != view.covered) { view.covered = c; if (!viewMoved) view.fit() }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ view }, Modifier.fillMaxSize())

        // The current tool's options, along the top.
        ToolOptions(st, viewMoved, onFit = { view.fit() }, Modifier.align(Alignment.TopCenter))

        // Size, eyedropper and opacity, down the side.
        if (st.tool != Tool.MOVE && st.tool != Tool.PICK)
            SideSliders(st, Modifier.align(if (right) Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = 4.dp))

        // A panel opens above the tool bar; touching the picture closes it.
        if (panel != null) {
            Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { panel = null })
            Surface(
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = BAR).fillMaxWidth()
                    .widthIn(max = 560.dp).heightIn(max = 460.dp),
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), tonalElevation = 3.dp, shadowElevation = 8.dp,
            ) {
                when (panel) {
                    Panel.TOOLS -> ToolsPanel(st) { panel = null }
                    Panel.BRUSH -> BrushPanel(st) { panel = null }
                    Panel.COLOR -> ColorPanel(st)
                    Panel.LAYERS -> LayersPanel(p, st, onImage = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                    Panel.MENU -> MenuPanel(
                        onExport = { panel = null; export(it) },
                        onFit = { panel = null; view.fit() },
                        onFlip = { panel = null; view.flip() },
                        onClear = { panel = null; confirmClear = true },
                        onImage = { panel = null; pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onExit = exit,
                    )
                    null -> {}
                }
            }
        }

        BottomBar(p, st, panel, Modifier.align(Alignment.BottomCenter)) { panel = if (panel == it) null else it }

        if (st.busy || saving) CircularProgressIndicator(Modifier.align(Alignment.Center))
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text(tr("Clear the layer?", "Wyczyścić warstwę?")) },
        text = { Text(tr("Everything on \"${p.layer.props.name}\" is removed. Undo brings it back.",
            "Wszystko na „${p.layer.props.name}” zostanie usunięte. Cofnij to przywraca.")) },
        confirmButton = { TextButton({ confirmClear = false; p.clearLayer() }) { Text(tr("Clear", "Wyczyść")) } },
        dismissButton = { TextButton({ confirmClear = false }) { Text(tr("Cancel", "Anuluj")) } },
    )
}

fun isPl() = java.util.Locale.getDefault().language == "pl"
fun toast(ctx: android.content.Context, en: String, pl: String) = Toast.makeText(ctx, if (isPl()) pl else en, Toast.LENGTH_SHORT).show()

@Composable
private fun t(en: String, pl: String) = tr(en, pl)

private fun toolIcon(t: Tool): ImageVector = when (t) {
    Tool.BRUSH -> Icons.Outlined.Brush
    Tool.ERASER -> Icons.Outlined.AutoFixNormal
    Tool.FILL -> Icons.Outlined.FormatColorFill
    Tool.MOVE -> Icons.Outlined.OpenWith
    Tool.PICK -> Icons.Outlined.Colorize
}

// ------------------------------------------------------------------------------------ bottom bar

@Composable
private fun BottomBar(p: Painting, st: EditorState, open: Panel?, modifier: Modifier, onPanel: (Panel) -> Unit) {
    Surface(modifier.fillMaxWidth(), tonalElevation = 2.dp, shadowElevation = 6.dp) {
        Row(Modifier.navigationBarsPadding().height(BAR).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            BarButton(toolIcon(st.tool), t("Tool: ", "Narzędzie: ") + t(st.tool.en, st.tool.pl), open == Panel.TOOLS) { onPanel(Panel.TOOLS) }
            // The brush, with its size.
            BarSlot(t("Brush", "Pędzel"), open == Panel.BRUSH, { onPanel(Panel.BRUSH) }) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Draw, null)
                    Text(sizeText(st.size), fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomEnd).offset(x = 10.dp, y = 8.dp))
                }
            }
            BarSlot(t("Color", "Kolor"), open == Panel.COLOR, { onPanel(Panel.COLOR) }) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(st.color))
                    .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
            }
            BarSlot(t("Layers", "Warstwy"), open == Panel.LAYERS, { onPanel(Panel.LAYERS) }) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Layers, null)
                    val n = if (p.version >= 0) p.current + 1 else 0
                    Text("$n", fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomEnd).offset(x = 8.dp, y = 8.dp))
                }
            }
            IconButton({ p.undo() }, enabled = p.canUndo) { Icon(Icons.AutoMirrored.Outlined.Undo, t("Undo", "Cofnij")) }
            IconButton({ p.redo() }, enabled = p.canRedo) { Icon(Icons.AutoMirrored.Outlined.Redo, t("Redo", "Ponów")) }
            BarButton(Icons.Outlined.Menu, t("Menu", "Menu"), open == Panel.MENU) { onPanel(Panel.MENU) }
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) =
    BarSlot(label, selected, onClick) { Icon(icon, null) }

@Composable
private fun BarSlot(label: String, selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) { content() }
}

private fun sizeText(s: Float) = if (s < 10) "%.1f".format(s) else s.toInt().toString()

// -------------------------------------------------------------------------------------- top bar

@Composable
private fun ToolOptions(st: EditorState, viewMoved: Boolean, onFit: () -> Unit, modifier: Modifier) {
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f), tonalElevation = 2.dp) {
        Row(Modifier.statusBarsPadding().height(44.dp).fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            when (st.tool) {
                Tool.BRUSH, Tool.ERASER -> {
                    Text(t("Stabilizer", "Stabilizator"), style = MaterialTheme.typography.labelLarge)
                    Slider(st.stabilizer.toFloat(), { st.changeStabilizer(Math.round(it)) }, Modifier.weight(1f).padding(horizontal = 8.dp),
                        valueRange = 0f..10f)
                    Text("${st.stabilizer}", Modifier.width(20.dp), style = MaterialTheme.typography.labelLarge)
                }
                Tool.FILL -> {
                    Text(t("Tolerance", "Tolerancja"), style = MaterialTheme.typography.labelLarge)
                    Slider(st.tolerance.toFloat(), { st.changeTolerance(it.toInt()) }, Modifier.weight(1f).padding(horizontal = 6.dp), valueRange = 0f..128f)
                    FilterChip(st.fillAll, { st.changeFillAll(!st.fillAll) }, { Text(t("All layers", "Wszystkie warstwy"), fontSize = 12.sp) })
                }
                Tool.MOVE -> Text(t("Drag to move the layer", "Przeciągnij, aby przesunąć warstwę"), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Tool.PICK -> Text(t("Touch the picture to pick a color", "Dotknij obrazu, aby pobrać kolor"), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            }
            if (viewMoved) IconButton(onFit) { Icon(Icons.Outlined.FitScreen, t("Fit to screen", "Dopasuj do ekranu")) }
        }
    }
}

// ----------------------------------------------------------------------------------- side sliders

/** Size from 0.5 to 400 pixels, finer at the small end. */
private const val MAX_SIZE = 400f
private fun sizeToPos(s: Float) = ((s - 0.5f) / (MAX_SIZE - 0.5f)).coerceIn(0f, 1f).pow(1f / 3f)
private fun posToSize(v: Float) = 0.5f + (MAX_SIZE - 0.5f) * v.pow(3f)

@Composable
private fun SideSliders(st: EditorState, modifier: Modifier) {
    Surface(modifier.width(SIDE), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        tonalElevation = 2.dp, shadowElevation = 4.dp) {
        Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (st.tool != Tool.FILL) {
                Text(sizeText(st.size), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text("px", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                VerticalSlider(sizeToPos(st.size), { st.size = (Math.round(posToSize(it) * 10) / 10f).coerceAtLeast(0.5f) }, Modifier.height(170.dp))
            }
            IconButton({ if (st.tool != Tool.PICK) { st.pickReturn = st.tool; st.tool = Tool.PICK } }) {
                Icon(Icons.Outlined.Colorize, t("Eyedropper", "Pipeta"))
            }
            VerticalSlider(st.opacity, { st.opacity = (Math.round(it * 100) / 100f).coerceIn(0.01f, 1f) }, Modifier.height(130.dp))
            Text("${Math.round(st.opacity * 100)}%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
    }
}

/** A slider standing up: the top is the most. */
@Composable
private fun VerticalSlider(value: Float, onChange: (Float) -> Unit, modifier: Modifier) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill = MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier.width(36.dp).padding(vertical = 6.dp)
        .pointerInput(Unit) {
            fun at(y: Float) = onChange((1f - y / size.height).coerceIn(0f, 1f))
            detectTapGestures { at(it.y) }
        }
        .pointerInput(Unit) {
            fun at(y: Float) = onChange((1f - y / size.height).coerceIn(0f, 1f))
            detectDragGestures(onDragStart = { at(it.y) }) { c, _ -> c.consume(); at(c.position.y) }
        }) {
        val h = maxHeight
        Box(Modifier.align(Alignment.Center).width(10.dp).fillMaxSize().clip(RoundedCornerShape(5.dp)).background(track))
        Box(Modifier.align(Alignment.BottomCenter).width(10.dp).height(h * value).clip(RoundedCornerShape(5.dp)).background(fill))
        Box(Modifier.align(Alignment.BottomCenter).offset(y = -(h - 0.dp) * value + 10.dp).size(20.dp).clip(CircleShape).background(fill)
            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape))
    }
}

// --------------------------------------------------------------------------------------- panels

@Composable
private fun PanelTitle(text: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        trailing()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolsPanel(st: EditorState, onDone: () -> Unit) {
    Column(Modifier.padding(bottom = 12.dp)) {
        PanelTitle(t("Tools", "Narzędzia"))
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Tool.entries.forEach { tool ->
                val sel = st.tool == tool
                Column(Modifier.width(96.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (sel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .clickable { st.pickReturn = null; st.tool = tool; onDone() }.padding(vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(toolIcon(tool), null)
                    Spacer(Modifier.height(6.dp))
                    Text(t(tool.en, tool.pl), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun BrushPanel(st: EditorState, onDone: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val previews = remember(ink) { BrushType.entries.associateWith { preview(it, ink.toArgbInt()) } }
    val erasing = st.tool == Tool.ERASER
    Column(Modifier.padding(bottom = 8.dp)) {
        PanelTitle(if (erasing) t("Eraser shape", "Kształt gumki") else t("Brushes", "Pędzle"))
        LazyColumn {
            items(BrushType.entries) { b ->
                val sel = st.active == b
                Row(Modifier.fillMaxWidth().clickable { st.pick(b); onDone() }
                    .background(if (sel) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t(b.en, b.pl), Modifier.width(120.dp), style = MaterialTheme.typography.bodyLarge)
                    Image(previews.getValue(b).asImageBitmap(), null, Modifier.weight(1f).height(44.dp), contentScale = ContentScale.Fit)
                }
            }
        }
    }
}

private fun Color.toArgbInt(): Int = AColor.argb((alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/** A sample stroke of [b], drawn with the real brush. */
private fun preview(b: BrushType, color: Int): Bitmap {
    val w = 360; val h = 72
    val tiles = StrokeTiles(w, h)
    val r = StrokeRenderer(tiles, b, min(b.size, 26f).coerceAtLeast(6f))
    for (i in 0..120) {
        val x = 20 + i * 2.67f
        val y = h / 2f + kotlin.math.sin(i / 120f * Math.PI * 2).toFloat() * 16
        r.add(x, y, 0.5f + 0.5f * kotlin.math.sin(i / 120f * Math.PI).toFloat())
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    tiles.drawTo(Canvas(out), Paint(Paint.FILTER_BITMAP_FLAG).apply { this.color = color; alpha = (b.opacity * 255).toInt() })
    return out
}

// ----------------------------------------------------------------------------------------- color

private val PALETTE = listOf(
    0xFF000000, 0xFF424242, 0xFF9E9E9E, 0xFFFFFFFF, 0xFF5D4037, 0xFFA1887F, 0xFFFFCCBC, 0xFFFFE0B2,
    0xFFD32F2F, 0xFFF44336, 0xFFFF9800, 0xFFFFC107, 0xFFFFEB3B, 0xFFCDDC39, 0xFF8BC34A, 0xFF388E3C,
    0xFF009688, 0xFF00BCD4, 0xFF03A9F4, 0xFF1976D2, 0xFF3F51B5, 0xFF673AB7, 0xFF9C27B0, 0xFFE91E63,
).map { it.toInt() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorPanel(st: EditorState) {
    val hsv = remember(st.color) { FloatArray(3).also { AColor.colorToHSV(st.color, it) } }
    // Hue is kept apart, so it doesn't jump when the color goes to grey.
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    fun set(h: Float, s: Float, v: Float, keep: Boolean = false) { hue = h; st.useColor(AColor.HSVToColor(floatArrayOf(h, s, v)), remember = keep) }
    var hex by remember(st.color) { mutableStateOf("%06X".format(st.color and 0xFFFFFF)) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        PanelTitle(t("Color", "Kolor")) {
            OutlinedTextField(hex, { v ->
                hex = v.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                if (hex.length == 6) st.useColor(hex.toLong(16).toInt())
            }, Modifier.width(130.dp), prefix = { Text("#") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), textStyle = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            // Saturation across, brightness up.
            val pure = Color(AColor.HSVToColor(floatArrayOf(hue, 1f, 1f)))
            BoxWithConstraints(Modifier.weight(1f).height(150.dp).clip(RoundedCornerShape(10.dp))
                .background(GBrush.horizontalGradient(listOf(Color.White, pure)))
                .pointerInput(hue) {
                    fun at(o: Offset) = set(hue, (o.x / size.width).coerceIn(0f, 1f), 1f - (o.y / size.height).coerceIn(0f, 1f))
                    detectTapGestures(onTap = { at(it) })
                }
                .pointerInput(hue) {
                    fun at(o: Offset) = set(hue, (o.x / size.width).coerceIn(0f, 1f), 1f - (o.y / size.height).coerceIn(0f, 1f))
                    detectDragGestures(onDragStart = { at(it) }, onDragEnd = { st.useColor(st.color) }) { c, _ -> c.consume(); at(c.position) }
                }) {
                Box(Modifier.fillMaxSize().background(GBrush.verticalGradient(listOf(Color.Transparent, Color.Black))))
                Box(Modifier.offset(x = maxWidth * hsv[1] - 9.dp, y = maxHeight * (1f - hsv[2]) - 9.dp).size(18.dp)
                    .border(2.dp, Color.White, CircleShape).border(3.dp, Color.Black.copy(alpha = 0.3f), CircleShape))
            }
            Spacer(Modifier.width(12.dp))
            // Hue, standing up.
            BoxWithConstraints(Modifier.width(28.dp).height(150.dp).clip(RoundedCornerShape(10.dp))
                .background(GBrush.verticalGradient((0..6).map { Color(AColor.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) }))
                .pointerInput(Unit) {
                    detectTapGestures { o -> set((o.y / size.height).coerceIn(0f, 1f) * 360f, max(hsvOf(st.color)[1], 0.05f), max(hsvOf(st.color)[2], 0.05f), true) }
                }
                .pointerInput(Unit) {
                    fun at(o: Offset) = set((o.y / size.height).coerceIn(0f, 0.999f) * 360f, max(hsvOf(st.color)[1], 0.05f), max(hsvOf(st.color)[2], 0.05f))
                    detectDragGestures(onDragStart = { at(it) }, onDragEnd = { st.useColor(st.color) }) { c, _ -> c.consume(); at(c.position) }
                }) {
                Box(Modifier.offset(y = maxHeight * (hue / 360f) - 3.dp).fillMaxWidth().height(6.dp).border(2.dp, Color.White, RoundedCornerShape(3.dp)))
            }
        }
        if (st.recent.isNotEmpty()) {
            Text(t("Recent", "Ostatnie"), Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge)
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                st.recent.forEach { Swatch(it, it == st.color) { st.useColor(it) } }
            }
        }
        Text(t("Colors", "Kolory"), Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge)
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PALETTE.forEach { Swatch(it, it == st.color) { st.useColor(it) } }
        }
    }
}

private fun hsvOf(c: Int) = FloatArray(3).also { AColor.colorToHSV(c, it) }

@Composable
private fun Swatch(c: Int, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(Color(c))
        .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
        .clickable(onClick = onClick))
}

// ---------------------------------------------------------------------------------------- layers

@Composable
private fun LayersPanel(p: Painting, st: EditorState, onImage: () -> Unit) {
    val ctx = LocalContext.current
    val v = p.version
    var rename by remember { mutableStateOf<Layer?>(null) }
    var blendMenu by remember { mutableStateOf(false) }
    var dragFrom by remember { mutableStateOf<LayerProps?>(null) }
    val full = p.layers.size >= p.maxLayers
    val en = !isPl()
    Column {
        PanelTitle(t("Layers", "Warstwy") + "  ${p.layers.size}") {
            IconButton({ if (full) toast(ctx, "No room for more layers", "Brak miejsca na kolejne warstwy") else p.addLayer(p.blankLayer(p.nextName(en))) }) {
                Icon(Icons.Outlined.Add, t("New layer", "Nowa warstwa"))
            }
            IconButton({ if (full) toast(ctx, "No room for more layers", "Brak miejsca na kolejne warstwy") else onImage() }) { Icon(Icons.Outlined.Image, t("Add a picture", "Dodaj obraz")) }
            IconButton({ if (full) toast(ctx, "No room for more layers", "Brak miejsca na kolejne warstwy") else p.duplicateLayer() }) { Icon(Icons.Outlined.ContentCopy, t("Duplicate", "Powiel")) }
            IconButton({ p.mergeDown() }, enabled = p.current > 0) { Icon(Icons.Outlined.CallMerge, t("Merge down", "Scal w dół")) }
            IconButton({ p.removeLayer() }, enabled = p.layers.size > 1) { Icon(Icons.Outlined.Delete, t("Delete layer", "Usuń warstwę")) }
        }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(p.layers.asReversed().toList(), key = { it.id }) { l ->
                val sel = l === p.layer
                Row(Modifier.fillMaxWidth().background(if (sel) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .clickable { if (sel) rename = l else { p.current = p.layers.indexOf(l); p.changed() } }.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    LayerThumb(p, l, v)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        // Tapping the selected layer again renames it.
                        Text(l.props.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                        Text("${Math.round(l.props.opacity * 100)}% · ${t(l.props.blend.en, l.props.blend.pl)}" +
                            if (l.props.lockAlpha) " · " + t("locked", "zablokowana") else "",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ p.setProps(l.props.copy(visible = !l.props.visible), l) }) {
                        Icon(if (l.props.visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, t("Show or hide", "Pokaż lub ukryj"))
                    }
                }
            }
        }
        // The paper under all layers.
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t("Paper", "Papier"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            FilterChip(p.paper == AColor.WHITE, { p.changePaper(AColor.WHITE) }, { Text(t("White", "Biały")) })
            Spacer(Modifier.width(6.dp))
            FilterChip(p.paper == 0, { p.changePaper(0) }, { Text(t("None", "Brak")) })
            Spacer(Modifier.width(6.dp))
            FilterChip(p.paper != 0 && p.paper != AColor.WHITE, { p.changePaper(st.color) }, { Text(t("Color", "Kolor")) })
        }
        HorizontalDivider()
        // The current layer's settings.
        val l = p.layer
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ p.moveLayer(p.current + 1) }, enabled = p.current < p.layers.lastIndex) { Icon(Icons.Outlined.ArrowUpward, t("Move up", "W górę")) }
            IconButton({ p.moveLayer(p.current - 1) }, enabled = p.current > 0) { Icon(Icons.Outlined.ArrowDownward, t("Move down", "W dół")) }
            IconButton({ p.setProps(l.props.copy(lockAlpha = !l.props.lockAlpha)) }) {
                Icon(if (l.props.lockAlpha) Icons.Outlined.Lock else Icons.Outlined.LockOpen, t("Lock transparency", "Zablokuj przezroczystość"),
                    tint = if (l.props.lockAlpha) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                TextButton({ blendMenu = true }) { Text(t(l.props.blend.en, l.props.blend.pl)) }
                DropdownMenu(blendMenu, { blendMenu = false }) {
                    Blend.entries.forEach { b ->
                        DropdownMenuItem({ Text(t(b.en, b.pl)) }, { blendMenu = false; p.setProps(l.props.copy(blend = b)) })
                    }
                }
            }
            Slider(l.props.opacity, { o ->
                if (dragFrom == null) dragFrom = l.props
                l.props = l.props.copy(opacity = o); l.dirty = true; p.changed()
            }, Modifier.weight(1f), onValueChangeFinished = {
                dragFrom?.let { if (it != l.props) p.push(ChangeProps(l, it, l.props)) }
                dragFrom = null
            })
        }
    }
    rename?.let { l ->
        var name by remember(l) { mutableStateOf(l.props.name) }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text(t("Layer name", "Nazwa warstwy")) },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true) },
            confirmButton = { TextButton({ if (name.isNotBlank()) p.setProps(l.props.copy(name = name.trim()), l); rename = null }) { Text("OK") } },
            dismissButton = { TextButton({ rename = null }) { Text(t("Cancel", "Anuluj")) } },
        )
    }
}

@Composable
private fun LayerThumb(p: Painting, l: Layer, version: Int) {
    val box = 52
    val img = remember(l, version) {
        val s = box * 2f / max(p.w, p.h)
        Bitmap.createScaledBitmap(l.bitmap, max(1, (p.w * s).toInt()), max(1, (p.h * s).toInt()), true).asImageBitmap()
    }
    Box(Modifier.size(box.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFE0E0E0))
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(p.w.toFloat() / p.h).background(if (p.paper == 0) Color.White else Color(p.paper))) {
            Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, alpha = if (l.props.visible) 1f else 0.35f)
        }
    }
}

// ------------------------------------------------------------------------------------------ menu

@Composable
private fun MenuPanel(onExport: (Boolean) -> Unit, onFit: () -> Unit, onFlip: () -> Unit, onClear: () -> Unit, onImage: () -> Unit, onExit: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
        PanelTitle(t("Menu", "Menu"))
        MenuRow(Icons.Outlined.SaveAlt, t("Save as a picture", "Zapisz jako obraz"), t("PNG in Pictures/Paint", "PNG w Obrazy/Paint")) { onExport(false) }
        MenuRow(Icons.Outlined.SaveAlt, t("Save as a picture, transparent", "Zapisz jako obraz, przezroczysty"), t("Without the paper", "Bez papieru")) { onExport(true) }
        MenuRow(Icons.Outlined.Image, t("Add a picture as a layer", "Dodaj obraz jako warstwę"), null, onImage)
        MenuRow(Icons.Outlined.FitScreen, t("Fit to screen", "Dopasuj do ekranu"), null, onFit)
        MenuRow(Icons.Outlined.Flip, t("Mirror the view", "Odbij widok"), t("Only on screen, to check the drawing", "Tylko na ekranie, do sprawdzenia rysunku"), onFlip)
        MenuRow(Icons.Outlined.LayersClear, t("Clear the layer", "Wyczyść warstwę"), null, onClear)
        MenuRow(Icons.AutoMirrored.Outlined.ArrowBack, t("Back to my drawings", "Wróć do rysunków"), t("Saved automatically", "Zapisywane automatycznie"), onExit)
    }
}

@Composable
private fun MenuRow(icon: ImageVector, title: String, summary: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (summary != null) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
