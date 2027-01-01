package org.sysreplace.paint

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

// ------------------------------------------------------------------------------------------ layers

/** How a layer mixes with the ones below it. Android 10+ only; older phones draw every layer as Normal. */
enum class Blend(val id: String, val en: String, val pl: String) {
    NORMAL("normal", "Normal", "Normalny"),
    MULTIPLY("multiply", "Multiply", "Mnożenie"),
    SCREEN("screen", "Screen", "Ekran"),
    OVERLAY("overlay", "Overlay", "Nakładka"),
    DARKEN("darken", "Darken", "Przyciemnianie"),
    LIGHTEN("lighten", "Lighten", "Rozjaśnianie"),
    ADD("add", "Add (glow)", "Dodawanie (blask)");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: NORMAL }
}

@RequiresApi(29)
private fun blendMode(b: Blend): BlendMode = when (b) {
    Blend.NORMAL -> BlendMode.SRC_OVER
    Blend.MULTIPLY -> BlendMode.MULTIPLY
    Blend.SCREEN -> BlendMode.SCREEN
    Blend.OVERLAY -> BlendMode.OVERLAY
    Blend.DARKEN -> BlendMode.DARKEN
    Blend.LIGHTEN -> BlendMode.LIGHTEN
    Blend.ADD -> BlendMode.PLUS
}

/** A layer's settings, kept apart from its pixels so undo can put them back. */
data class LayerProps(val name: String, val visible: Boolean = true, val opacity: Float = 1f,
                      val blend: Blend = Blend.NORMAL, val lockAlpha: Boolean = false)

class Layer(val id: Long, var props: LayerProps, var bitmap: Bitmap) {
    /** Changed since the last save. */
    @Volatile var dirty = true

    /** The paint that puts this layer on the ones below: its opacity and blend mode. */
    fun paint(into: Paint = Paint()): Paint = into.apply {
        reset()
        isFilterBitmap = true
        alpha = (props.opacity * 255).toInt().coerceIn(0, 255)
        if (Build.VERSION.SDK_INT >= 29) blendMode = blendMode(props.blend)
    }
}

// ---------------------------------------------------------------------------------------- undo steps

/** One step that undo and redo can take back and forth. */
interface Op {
    fun undo(p: Painting)
    fun redo(p: Painting)
    /** Memory it holds, for the undo budget. */
    val bytes: Long
}

/**
 * Pixels of a part of one layer. Undo and redo are the same move: swap what's on the layer with what
 * this step holds. So a stroke costs only the rectangle it touched.
 */
class Patch(private val layer: Layer, private val x: Int, private val y: Int, private var pixels: Bitmap) : Op {
    private fun swap() {
        val now = Bitmap.createBitmap(layer.bitmap, x, y, pixels.width, pixels.height)
        Canvas(layer.bitmap).drawBitmap(pixels, x.toFloat(), y.toFloat(), SRC)
        pixels = now
        layer.dirty = true
    }
    override fun undo(p: Painting) = swap()
    override fun redo(p: Painting) = swap()
    override val bytes get() = pixels.byteCount.toLong()

    companion object {
        val SRC = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        /** The step for changing [r] of [layer]: call before drawing. */
        fun before(layer: Layer, r: Rect) = Patch(layer, r.left, r.top, Bitmap.createBitmap(layer.bitmap, r.left, r.top, r.width(), r.height()))
    }
}

class AddLayer(private val index: Int, private val layer: Layer) : Op {
    override fun undo(p: Painting) { p.layers.remove(layer); p.current = (index - 1).coerceIn(0, p.layers.lastIndex) }
    override fun redo(p: Painting) { p.layers.add(index, layer); p.current = index }
    override val bytes get() = layer.bitmap.byteCount.toLong()
}

class RemoveLayer(private val index: Int, private val layer: Layer) : Op {
    override fun undo(p: Painting) { p.layers.add(index, layer); p.current = index }
    override fun redo(p: Painting) { p.layers.remove(layer); p.current = index.coerceIn(0, p.layers.lastIndex) }
    override val bytes get() = layer.bitmap.byteCount.toLong()
}

class MoveLayer(private val from: Int, private val to: Int) : Op {
    override fun undo(p: Painting) { p.layers.add(from, p.layers.removeAt(to)); p.current = from }
    override fun redo(p: Painting) { p.layers.add(to, p.layers.removeAt(from)); p.current = to }
    override val bytes get() = 0L
}

class ChangeProps(private val layer: Layer, private val before: LayerProps, private val after: LayerProps) : Op {
    override fun undo(p: Painting) { layer.props = before; layer.dirty = true }
    override fun redo(p: Painting) { layer.props = after; layer.dirty = true }
    override val bytes get() = 0L
}

class ChangePaper(private val before: Int, private val after: Int) : Op {
    override fun undo(p: Painting) { p.paper = before }
    override fun redo(p: Painting) { p.paper = after }
    override val bytes get() = 0L
}

class Steps(private val ops: List<Op>) : Op {
    override fun undo(p: Painting) = ops.asReversed().forEach { it.undo(p) }
    override fun redo(p: Painting) = ops.forEach { it.redo(p) }
    override val bytes get() = ops.sumOf { it.bytes }
}

// ------------------------------------------------------------------------------------------ painting

/**
 * An open painting: its layers (bottom first), the paper under them, and undo. Changed on the main
 * thread only; saving reads it on another thread, holding [lock] while it reads a layer's pixels.
 */
class Painting(val id: String, val w: Int, val h: Int) {
    val layers = mutableListOf<Layer>()
    var current = 0
    /** The paper under the layers; 0 is transparent. */
    var paper = Color.WHITE
    val lock = Any()
    @Volatile var metaDirty = true

    private val undos = ArrayDeque<Op>()
    private val redos = ArrayDeque<Op>()

    /** Goes up at every change, so Compose redraws what shows the painting (layer list, undo button). */
    var version by mutableIntStateOf(0)
        private set
    /** Redraws the canvas. */
    var onChange: (() -> Unit)? = null

    val layer: Layer get() = layers[current.coerceIn(0, layers.lastIndex)]
    val canUndo get() = version >= 0 && undos.isNotEmpty()
    val canRedo get() = version >= 0 && redos.isNotEmpty()

    private val layerBytes get() = w.toLong() * h * 4
    private val maxMemory = Runtime.getRuntime().maxMemory()

    /** As many layers as fit in about half of the app's memory (2 to 40). */
    val maxLayers: Int get() = (maxMemory * 0.5 / layerBytes).toInt().coerceIn(2, 40)
    private val undoBudget: Long get() = min(160L shl 20, maxMemory / 4)

    fun changed() {
        metaDirty = true
        version++
        onChange?.invoke()
    }

    /** Records [op], which has already been done. */
    fun push(op: Op) {
        undos.addLast(op)
        redos.clear()
        var total = undos.sumOf { it.bytes }
        while (undos.size > 1 && (undos.size > 100 || total > undoBudget)) total -= undos.removeFirst().bytes
        changed()
    }

    fun undo() { val op = undos.removeLastOrNull() ?: return; synchronized(lock) { op.undo(this) }; redos.addLast(op); changed() }
    fun redo() { val op = redos.removeLastOrNull() ?: return; synchronized(lock) { op.redo(this) }; undos.addLast(op); changed() }

    /** Layer ids only go up, so a layer brought back by undo never shares one. */
    var nextId = 1L
    fun newId(): Long = nextId++

    fun blankLayer(name: String) = Layer(newId(), LayerProps(name), Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))

    /** "Layer 3": the first number no layer uses yet. */
    fun nextName(en: Boolean): String {
        val base = if (en) "Layer" else "Warstwa"
        var n = layers.size + 1
        while (layers.any { it.props.name == "$base $n" }) n++
        return "$base $n"
    }

    // --- layer actions: each is one undo step

    fun addLayer(layer: Layer, above: Int = current) {
        val i = (above + 1).coerceIn(0, layers.size)
        layers.add(i, layer); current = i
        push(AddLayer(i, layer))
    }

    fun removeLayer() {
        if (layers.size <= 1) return
        val i = current.coerceIn(0, layers.lastIndex)
        val l = layers.removeAt(i)
        current = (i - 1).coerceAtLeast(0)
        push(RemoveLayer(i, l))
    }

    fun duplicateLayer() {
        val src = layer
        val copy = Layer(newId(), src.props.copy(name = src.props.name + " +"), src.bitmap.copy(Bitmap.Config.ARGB_8888, true))
        addLayer(copy)
    }

    fun moveLayer(to: Int) {
        val from = current
        if (to !in layers.indices || to == from) return
        layers.add(to, layers.removeAt(from)); current = to
        push(MoveLayer(from, to))
    }

    /** Puts the current layer onto the one below, with its opacity and blend mode. */
    fun mergeDown() {
        val i = current
        if (i <= 0) return
        val top = layers[i]; val below = layers[i - 1]
        val patch = Patch.before(below, Rect(0, 0, w, h))
        synchronized(lock) {
            if (top.props.visible) Canvas(below.bitmap).drawBitmap(top.bitmap, 0f, 0f, top.paint())
            below.dirty = true
        }
        layers.removeAt(i); current = i - 1
        push(Steps(listOf(patch, RemoveLayer(i, top))))
    }

    fun setProps(props: LayerProps, layer: Layer = this.layer) {
        if (props == layer.props) return
        val before = layer.props
        layer.props = props
        layer.dirty = true
        push(ChangeProps(layer, before, props))
    }

    fun changePaper(color: Int) {
        if (color == paper) return
        val before = paper
        paper = color
        push(ChangePaper(before, color))
    }

    fun clearLayer() {
        val l = layer
        val patch = Patch.before(l, Rect(0, 0, w, h))
        synchronized(lock) { l.bitmap.eraseColor(0); l.dirty = true }
        push(patch)
    }

    /** Draws [block] onto the current layer as one undo step covering [r]. */
    fun paintOn(r: Rect, layer: Layer = this.layer, block: (Canvas) -> Unit) {
        if (!r.intersect(0, 0, w, h) || r.isEmpty) return
        val patch = Patch.before(layer, r)
        synchronized(lock) { block(Canvas(layer.bitmap)); layer.dirty = true }
        push(patch)
    }

    // --- drawing the whole picture

    /** Every visible layer of [list], onto [c] (in picture coordinates). */
    fun drawLayers(c: Canvas, paint: Paint, list: List<Layer> = layers) {
        for (l in list) if (l.props.visible) c.drawBitmap(l.bitmap, 0f, 0f, l.paint(paint))
    }

    /** The finished picture at [scale], on the paper (or transparent). */
    fun render(scale: Float = 1f, withPaper: Boolean = true, list: List<Layer> = layers.toList(), paper: Int = this.paper): Bitmap {
        val bw = max(1, (w * scale).toInt()); val bh = max(1, (h * scale).toInt())
        val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        if (withPaper && paper != 0) c.drawColor(paper)
        c.scale(bw.toFloat() / w, bh.toFloat() / h)
        synchronized(lock) { drawLayers(c, Paint(Paint.FILTER_BITMAP_FLAG), list) }
        return out
    }

    /** The color at a point of the finished picture, or null where it's transparent. */
    fun colorAt(x: Int, y: Int): Int? {
        if (x !in 0 until w || y !in 0 until h) return null
        val one = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val c = Canvas(one)
        if (paper != 0) c.drawColor(paper)
        c.translate(-x.toFloat(), -y.toFloat())
        drawLayers(c, Paint())
        val px = one.getPixel(0, 0)
        return if (Color.alpha(px) < 8) null else px or 0xFF000000.toInt()
    }
}

// -------------------------------------------------------------------------------------------- brushes

enum class Kind { LINE, DAB, NIB }

/**
 * A brush: how a stroke is laid down. [spacing] is the gap between dabs as a part of the size, [flow]
 * how much each dab adds (a stroke never goes past its opacity, however much it overlaps itself).
 */
enum class BrushType(val id: String, val en: String, val pl: String, val kind: Kind, val size: Float, val opacity: Float,
                     val spacing: Float = 0.1f, val flow: Float = 1f, val soft: Boolean = false, val grain: Boolean = false) {
    PEN("pen", "Pen", "Pióro", Kind.LINE, 8f, 1f),
    PENCIL("pencil", "Pencil", "Ołówek", Kind.DAB, 5f, 0.9f, spacing = 0.18f, flow = 0.55f, grain = true),
    MARKER("marker", "Marker", "Marker", Kind.LINE, 30f, 0.5f),
    SOFT("soft", "Soft brush", "Miękki pędzel", Kind.DAB, 40f, 1f, spacing = 0.08f, flow = 0.3f, soft = true),
    AIRBRUSH("airbrush", "Airbrush", "Aerograf", Kind.DAB, 120f, 1f, spacing = 0.06f, flow = 0.06f, soft = true),
    CALLIGRAPHY("calligraphy", "Calligraphy", "Kaligrafia", Kind.NIB, 20f, 1f);

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: PEN }
}

/** Dab shapes, drawn once: white with the shape in the alpha. */
object Dabs {
    val soft: Bitmap by lazy {
        val s = 128
        Bitmap.createBitmap(s, s, Bitmap.Config.ALPHA_8).also {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(s / 2f, s / 2f, s / 2f, intArrayOf(Color.WHITE, 0xB0FFFFFF.toInt(), 0x40FFFFFF, 0),
                floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
            Canvas(it).drawCircle(s / 2f, s / 2f, s / 2f, p)
        }
    }
    /** Round with a speckled grain, like graphite on paper. */
    val grain: Bitmap by lazy {
        val s = 64
        val r = Random(7)
        val px = IntArray(s * s) { i ->
            val x = i % s - s / 2 + 0.5f; val y = i / s - s / 2 + 0.5f
            val d = hypot(x, y) / (s / 2f)
            if (d > 1f) 0 else {
                val a = (r.nextFloat() * 1.4f - 0.2f).coerceIn(0f, 1f) * (1f - d * d * 0.6f)
                Color.argb((a * 255).toInt(), 255, 255, 255)
            }
        }
        Bitmap.createBitmap(px, s, s, Bitmap.Config.ARGB_8888).extractAlpha()
    }
}

// ---------------------------------------------------------------------------------------- the stroke

/**
 * The stroke being drawn, before it goes onto the layer: a grid of small alpha-only tiles, made only
 * where the stroke passes. Only the tiles that change are sent to the screen again, which keeps big
 * canvases smooth. The color and opacity are put on when it's shown and when it's finished.
 */
class StrokeTiles(private val w: Int, private val h: Int) {
    private val cols = (w + T - 1) / T
    private val rows = (h + T - 1) / T
    private val tiles = arrayOfNulls<Bitmap>(cols * rows)
    private val used = ArrayList<Int>()
    private val spare = ArrayList<Bitmap>()
    private val canvas = Canvas()
    /** What the stroke has touched so far. */
    val bounds = Rect()
    val isEmpty get() = used.isEmpty()

    fun paint(l: Float, t: Float, r: Float, b: Float, block: (Canvas) -> Unit) {
        val x0 = max(0, l.toInt() - 2); val y0 = max(0, t.toInt() - 2)
        val x1 = min(w, r.toInt() + 3); val y1 = min(h, b.toInt() + 3)
        if (x0 >= x1 || y0 >= y1) return
        if (bounds.isEmpty) bounds.set(x0, y0, x1, y1) else bounds.union(x0, y0, x1, y1)
        for (ty in y0 / T..(y1 - 1) / T) for (tx in x0 / T..(x1 - 1) / T) {
            val i = ty * cols + tx
            val tile = tiles[i] ?: (spare.removeLastOrNull()?.also { it.eraseColor(0) }
                ?: Bitmap.createBitmap(T, T, Bitmap.Config.ALPHA_8)).also { tiles[i] = it; used += i }
            canvas.setBitmap(tile)
            canvas.save()
            canvas.translate(-(tx * T).toFloat(), -(ty * T).toFloat())
            block(canvas)
            canvas.restore()
        }
        canvas.setBitmap(null)
    }

    /** Draws the stroke with [paint] (its color, opacity and how it mixes). */
    fun drawTo(c: Canvas, paint: Paint) {
        for (i in used) c.drawBitmap(tiles[i]!!, (i % cols * T).toFloat(), (i / cols * T).toFloat(), paint)
    }

    fun clear() {
        for (i in used) { spare += tiles[i]!!; tiles[i] = null }
        used.clear()
        bounds.setEmpty()
        // A few spare tiles stay for the next stroke; the rest go back to memory.
        while (spare.size > 64) spare.removeAt(spare.lastIndex)
    }

    companion object { const val T = 256 }
}

/**
 * Lays one stroke into [tiles] from the points it's given (picture coordinates, pressure 0–1), with
 * [brush] at [size] pixels. Keeps the distance left over between dabs so spacing stays even.
 */
class StrokeRenderer(private val tiles: StrokeTiles, private val brush: BrushType, private val size: Float) {
    private var lx = 0f; private var ly = 0f; private var lp = 1f
    private var started = false
    private var left = 0f
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dab = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()
    private val path = Path()
    private val nibAngle = (-45.0 * Math.PI / 180).toFloat()

    fun add(x: Float, y: Float, pressure: Float) {
        val p = pressure.coerceIn(0.05f, 1f)
        if (!started) { started = true; lx = x; ly = y; lp = p; first(x, y, p); return }
        when (brush.kind) {
            Kind.LINE -> segment(x, y, p)
            Kind.DAB -> dabs(x, y, p)
            Kind.NIB -> nib(x, y, p)
        }
        lx = x; ly = y; lp = p
    }

    private fun width(p: Float) = max(1f, size * p)

    private fun first(x: Float, y: Float, p: Float) {
        when (brush.kind) {
            Kind.LINE -> { val r = width(p) / 2; tiles.paint(x - r, y - r, x + r, y + r) { it.drawCircle(x, y, r, fill) } }
            Kind.DAB -> { stamp(x, y, p); left = max(0.7f, brush.spacing * width(p)) }
            Kind.NIB -> nib(x + 0.01f, y + 0.01f, p)
        }
    }

    private fun segment(x: Float, y: Float, p: Float) {
        val wdt = width((p + lp) / 2)
        line.strokeWidth = wdt
        val r = wdt / 2 + 1
        tiles.paint(min(lx, x) - r, min(ly, y) - r, max(lx, x) + r, max(ly, y) + r) { it.drawLine(lx, ly, x, y, line) }
    }

    private fun dabs(x: Float, y: Float, p: Float) {
        val dist = hypot(x - lx, y - ly)
        if (dist <= 0f) return
        var d = left // how far along this segment the next dab goes
        while (d <= dist) {
            val t = d / dist
            val pp = lp + (p - lp) * t
            stamp(lx + (x - lx) * t, ly + (y - ly) * t, pp)
            d += max(0.7f, brush.spacing * width(pp))
        }
        left = d - dist
    }

    private fun stamp(x: Float, y: Float, p: Float) {
        val r = width(p) / 2
        dab.alpha = (brush.flow * 255 * (if (brush.soft) 1f else 0.6f + 0.4f * p)).toInt().coerceIn(1, 255)
        dst.set(x - r, y - r, x + r, y + r)
        val bmp = if (brush.grain) Dabs.grain else Dabs.soft
        tiles.paint(dst.left, dst.top, dst.right, dst.bottom) { it.drawBitmap(bmp, null, dst, dab) }
    }

    /** A flat nib held at 45°: wide when moving across it, thin when moving along it. */
    private fun nib(x: Float, y: Float, p: Float) {
        val hw = width(p) / 2
        val nx = cos(nibAngle) * hw; val ny = sin(nibAngle) * hw
        val plx = cos(nibAngle) * width(lp) / 2; val ply = sin(nibAngle) * width(lp) / 2
        path.rewind()
        path.moveTo(lx + plx, ly + ply); path.lineTo(x + nx, y + ny); path.lineTo(x - nx, y - ny); path.lineTo(lx - plx, ly - ply); path.close()
        line.strokeWidth = max(1f, hw * 0.25f)
        val r = hw + 2
        tiles.paint(min(lx, x) - r, min(ly, y) - r, max(lx, x) + r, max(ly, y) + r) {
            it.drawPath(path, fill)
            it.drawLine(lx, ly, x, y, line)
        }
    }
}

// ------------------------------------------------------------------------------------------- fill

object Fill {
    /**
     * The area a fill at (x, y) covers: pixels like the one tapped (within [tolerance], 0–255), joined
     * up, then grown by [grow] pixels so it reaches under the soft edges of lines. [ref] is read as
     * straight ARGB. Returns the fill as a mask image and its bounds, or null if nothing is filled.
     */
    fun area(ref: IntArray, w: Int, h: Int, x: Int, y: Int, tolerance: Int, grow: Int): Pair<Bitmap, Rect>? {
        if (x !in 0 until w || y !in 0 until h) return null
        val target = ref[y * w + x]
        val mask = BooleanArray(w * h)
        fun like(c: Int): Boolean {
            val ta = target ushr 24; val ca = c ushr 24
            if (ta == 0 && ca == 0) return true
            return kotlin.math.abs(ta - ca) <= tolerance &&
                kotlin.math.abs((target shr 16 and 255) - (c shr 16 and 255)) <= tolerance &&
                kotlin.math.abs((target shr 8 and 255) - (c shr 8 and 255)) <= tolerance &&
                kotlin.math.abs((target and 255) - (c and 255)) <= tolerance
        }
        var minX = x; var maxX = x; var minY = y; var maxY = y
        var stack = IntArray(4096)
        var top = 0
        fun push(i: Int) { if (top == stack.size) stack = stack.copyOf(top * 2); stack[top++] = i }
        push(y * w + x)
        while (top > 0) {
            val s = stack[--top]
            val sy = s / w
            var lx = s % w
            if (mask[s]) continue
            while (lx > 0 && !mask[sy * w + lx - 1] && like(ref[sy * w + lx - 1])) lx--
            var above = false; var below = false
            var cx = lx
            while (cx < w && !mask[sy * w + cx] && like(ref[sy * w + cx])) {
                mask[sy * w + cx] = true
                if (sy > 0) {
                    val u = (sy - 1) * w + cx
                    val ok = !mask[u] && like(ref[u])
                    if (ok && !above) push(u)
                    above = ok
                }
                if (sy < h - 1) {
                    val d = (sy + 1) * w + cx
                    val ok = !mask[d] && like(ref[d])
                    if (ok && !below) push(d)
                    below = ok
                }
                cx++
            }
            if (lx < minX) minX = lx
            if (cx - 1 > maxX) maxX = cx - 1
            if (sy < minY) minY = sy
            if (sy > maxY) maxY = sy
        }
        // Grow the area, one pixel at a time, inside its bounds plus the growth.
        val r = Rect(max(0, minX - grow), max(0, minY - grow), min(w, maxX + grow + 1), min(h, maxY + grow + 1))
        var m = mask
        repeat(grow) {
            val n = m.copyOf()
            for (yy in r.top until r.bottom) for (xx in r.left until r.right) {
                val i = yy * w + xx
                if (m[i]) continue
                if ((xx > 0 && m[i - 1]) || (xx < w - 1 && m[i + 1]) || (yy > 0 && m[i - w]) || (yy < h - 1 && m[i + w])) n[i] = true
            }
            m = n
        }
        val bw = r.width(); val bh = r.height()
        if (bw <= 0 || bh <= 0) return null
        val px = IntArray(bw * bh)
        for (yy in 0 until bh) for (xx in 0 until bw) if (m[(yy + r.top) * w + xx + r.left]) px[yy * bw + xx] = -1
        val bmp = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888).extractAlpha()
        return bmp to r
    }
}
