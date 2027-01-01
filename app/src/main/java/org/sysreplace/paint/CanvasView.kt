package org.sysreplace.paint

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Shows the painting and takes the touches: one finger uses the tool, two fingers move, zoom and turn
 * the canvas. A quick tap with two fingers undoes, with three redoes.
 */
@SuppressLint("ViewConstructor")
class CanvasView(ctx: Context, val painting: Painting, private val st: EditorState) : View(ctx) {
    private val m = Matrix()
    private val inv = Matrix()
    private var fitted = false
    /** Where the tool bars cover the view, so "fit" keeps the picture clear of them. */
    var covered = RectF()
    /** Called when the view is moved away from fitting the screen, or back. */
    var onViewChanged: ((Boolean) -> Unit)? = null

    private val tiles = StrokeTiles(painting.w, painting.h)
    private var renderer: StrokeRenderer? = null
    private var strokeTool = Tool.BRUSH
    private var strokeOpacity = 1f
    private val strokePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val layerPaint = Paint()
    private val plain = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paperPaint = Paint()
    private val shadow = Paint().apply { color = 0x33000000 }
    private val checker = Paint().apply {
        val b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        val c = Canvas(b); val g = Paint().apply { color = 0xFFD8D8D8.toInt() }
        c.drawRect(0f, 0f, 8f, 8f, g); c.drawRect(8f, 8f, 16f, 16f, g)
        shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private val rect = RectF()
    private val pts = FloatArray(2)
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private val main = Handler(Looper.getMainLooper())

    // touch state
    private var gesture = false
    private var ignoring = false
    private var downTime = 0L
    private var maxPointers = 0
    private var tap = false
    private val starts = HashMap<Int, Pair<Float, Float>>()
    private val gStart = Matrix()
    private var g0x = 0f; private var g0y = 0f; private var g1x = 0f; private var g1y = 0f; private var gCount = 0
    private var sx = 0f; private var sy = 0f // steadied point
    private var lastPressure = 1f
    private var strokeLength = 0f
    private var lastRawX = 0f; private var lastRawY = 0f
    private var moveFromX = 0f; private var moveFromY = 0f
    private var moveDx = 0f; private var moveDy = 0f
    private var moving = false

    init {
        painting.onChange = { invalidate() }
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (!fitted || (oldw > 0 && (w != oldw || h != oldh))) fit()
    }

    /** Fits the whole picture in the free part of the screen. */
    fun fit() {
        if (width == 0 || height == 0) return
        fitted = true
        val aw = width - covered.left - covered.right
        val ah = height - covered.top - covered.bottom
        val margin = 12 * resources.displayMetrics.density
        val s = min((aw - 2 * margin) / painting.w, (ah - 2 * margin) / painting.h).coerceAtLeast(0.01f)
        m.reset()
        m.setScale(s, s)
        m.postTranslate(covered.left + (aw - painting.w * s) / 2, covered.top + (ah - painting.h * s) / 2)
        onViewChanged?.invoke(false)
        invalidate()
    }

    /** Mirrors the view (not the picture), to check the drawing with fresh eyes. */
    fun flip() {
        m.postScale(-1f, 1f, width / 2f, height / 2f)
        onViewChanged?.invoke(true)
        invalidate()
    }

    private val scale: Float get() { val v = FloatArray(9); m.getValues(v); return hypot(v[Matrix.MSCALE_X], v[Matrix.MSKEW_Y]) }

    // ------------------------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        c.drawColor(if (isDark()) 0xFF2A2A2A.toInt() else 0xFFBDBDBD.toInt())
        c.save()
        c.concat(m)
        val p = painting
        val s = scale
        // A thin shadow around the sheet.
        val e = 3f / s
        c.drawRect(-e, -e, p.w + e, p.h + e, shadow)
        rect.set(0f, 0f, p.w.toFloat(), p.h.toFloat())
        if (p.paper == 0) {
            c.save(); c.scale(1f / s, 1f / s); c.drawRect(0f, 0f, p.w * s, p.h * s, checker); c.restore()
        } else { paperPaint.color = p.paper; c.drawRect(rect, paperPaint) }
        // Up close the pixels show sharp, like in any paint app.
        val smooth = s < 2.5f
        plain.isFilterBitmap = smooth
        strokePaint.isFilterBitmap = smooth
        val cur = p.layer
        for (l in p.layers) {
            if (!l.props.visible) continue
            val live = l === cur && (renderer != null || moving)
            if (live) {
                c.saveLayer(rect, l.paint(layerPaint).apply { isFilterBitmap = smooth })
                if (moving) c.drawBitmap(l.bitmap, moveDx, moveDy, plain) else c.drawBitmap(l.bitmap, 0f, 0f, plain)
                if (renderer != null) tiles.drawTo(c, strokePaint)
                c.restore()
            } else c.drawBitmap(l.bitmap, 0f, 0f, l.paint(layerPaint).apply { isFilterBitmap = smooth })
        }
        c.restore()
    }

    private fun isDark() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** The stroke's color, opacity and how it goes onto the layer. */
    private fun setupStrokePaint(tool: Tool, opacity: Float) {
        strokePaint.color = st.color
        strokePaint.alpha = (opacity * 255).toInt().coerceIn(0, 255)
        strokePaint.xfermode = when {
            tool == Tool.ERASER -> PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            painting.layer.props.lockAlpha -> PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
            else -> null
        }
    }

    // ------------------------------------------------------------------------------------ touches

    private fun toPicture(x: Float, y: Float): FloatArray {
        m.invert(inv)
        pts[0] = x; pts[1] = y
        inv.mapPoints(pts)
        return pts
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                gesture = false; ignoring = st.busy; tap = true; maxPointers = 1
                downTime = e.eventTime
                starts.clear(); starts[e.getPointerId(0)] = e.x to e.y
                if (!ignoring) begin(e)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = max(maxPointers, e.pointerCount)
                val i = e.actionIndex
                starts[e.getPointerId(i)] = e.getX(i) to e.getY(i)
                if (!gesture) {
                    // A second finger soon after the first: it was meant as a gesture, so the line goes.
                    if (renderer != null && e.eventTime - downTime > 250 && strokeLength > slop * 3) return true
                    cancelTool()
                    gesture = true
                }
                startGesture(e, -1)
            }
            MotionEvent.ACTION_MOVE -> {
                if (tap) for (i in 0 until e.pointerCount) {
                    val s0 = starts[e.getPointerId(i)] ?: continue
                    if (hypot(e.getX(i) - s0.first, e.getY(i) - s0.second) > slop) tap = false
                }
                if (gesture) moveGesture(e) else if (!ignoring) move(e)
            }
            MotionEvent.ACTION_POINTER_UP -> if (gesture) startGesture(e, e.actionIndex)
            MotionEvent.ACTION_UP -> {
                if (gesture) {
                    gesture = false
                    if (tap && st.gestures && e.eventTime - downTime < 350) {
                        if (maxPointers == 2) painting.undo() else if (maxPointers >= 3) painting.redo()
                    }
                } else if (!ignoring) end(e)
            }
            MotionEvent.ACTION_CANCEL -> { cancelTool(); gesture = false }
        }
        return true
    }

    private fun startGesture(e: MotionEvent, leaving: Int) {
        val idx = (0 until e.pointerCount).filter { it != leaving }
        gCount = min(2, idx.size)
        if (gCount == 0) return
        gStart.set(m)
        g0x = e.getX(idx[0]); g0y = e.getY(idx[0])
        if (gCount == 2) { g1x = e.getX(idx[1]); g1y = e.getY(idx[1]) }
    }

    private fun moveGesture(e: MotionEvent) {
        if (gCount == 0 || e.pointerCount < gCount) return
        m.set(gStart)
        if (gCount == 1) {
            m.postTranslate(e.getX(0) - g0x, e.getY(0) - g0y)
        } else {
            val ax = e.getX(0); val ay = e.getY(0); val bx = e.getX(1); val by = e.getY(1)
            val mx0 = (g0x + g1x) / 2; val my0 = (g0y + g1y) / 2
            val mx = (ax + bx) / 2; val my = (ay + by) / 2
            val d0 = max(1f, hypot(g1x - g0x, g1y - g0y)); val d = max(1f, hypot(bx - ax, by - ay))
            val was = scaleOf(gStart)
            val ds = (d / d0).coerceIn(0.02f / was, 40f / was)
            val rot = Math.toDegrees((atan2(by - ay, bx - ax) - atan2(g1y - g0y, g1x - g0x)).toDouble()).toFloat()
            m.postTranslate(-mx0, -my0)
            m.postScale(ds, ds)
            m.postRotate(rot)
            m.postTranslate(mx, my)
            // Snap straight when it's nearly straight.
            val v = FloatArray(9); m.getValues(v)
            val angle = Math.toDegrees(atan2(v[Matrix.MSKEW_Y].toDouble(), v[Matrix.MSCALE_X].toDouble())).toFloat()
            val near = Math.round(angle / 90f) * 90f
            if (abs(angle - near) < 4f) m.postRotate(near - angle, mx, my)
        }
        onViewChanged?.invoke(true)
        invalidate()
    }

    private fun scaleOf(mx: Matrix): Float { val v = FloatArray(9); mx.getValues(v); return hypot(v[Matrix.MSCALE_X], v[Matrix.MSKEW_Y]) }

    private fun toolFor(e: MotionEvent): Tool =
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER) Tool.ERASER else st.tool

    private fun pressureOf(e: MotionEvent, i: Int = -1): Float {
        if (!st.pressure || e.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS) return 1f
        return (if (i < 0) e.pressure else e.getHistoricalPressure(i)).coerceIn(0.1f, 1f)
    }

    private fun begin(e: MotionEvent) {
        val (x, y) = toPicture(e.x, e.y).let { it[0] to it[1] }
        when (val tool = toolFor(e)) {
            Tool.BRUSH, Tool.ERASER -> {
                val l = painting.layer
                if (!l.props.visible) { ignoring = true; toast("This layer is hidden", "Ta warstwa jest ukryta"); return }
                strokeTool = tool
                val brush = if (tool == Tool.ERASER) st.eraser else st.brush
                val size = if (tool == st.tool) st.size else brush.size
                strokeOpacity = if (tool == st.tool) st.opacity else 1f
                setupStrokePaint(tool, strokeOpacity)
                tiles.clear()
                renderer = StrokeRenderer(tiles, brush, size)
                sx = x; sy = y; strokeLength = 0f
                lastRawX = x; lastRawY = y
                lastPressure = pressureOf(e)
                renderer!!.add(x, y, lastPressure)
                invalidate()
            }
            Tool.MOVE -> { moving = true; moveFromX = x; moveFromY = y; moveDx = 0f; moveDy = 0f }
            Tool.PICK -> pick(x, y)
            Tool.FILL -> {}
        }
    }

    private fun move(e: MotionEvent) {
        val r = renderer
        when {
            r != null -> {
                val a = 1f / (1f + st.stabilizer * 0.9f)
                for (h in 0 until e.historySize) feed(r, e.getHistoricalX(h), e.getHistoricalY(h), pressureOf(e, h), a)
                feed(r, e.x, e.y, pressureOf(e), a)
                invalidate()
            }
            moving -> {
                val p = toPicture(e.x, e.y)
                moveDx = p[0] - moveFromX; moveDy = p[1] - moveFromY
                invalidate()
            }
            st.tool == Tool.PICK -> { val p = toPicture(e.x, e.y); pick(p[0], p[1]) }
        }
    }

    private fun feed(r: StrokeRenderer, vx: Float, vy: Float, pressure: Float, a: Float) {
        val p = toPicture(vx, vy)
        strokeLength += hypot(p[0] - lastRawX, p[1] - lastRawY) * scale
        lastRawX = p[0]; lastRawY = p[1]
        sx += (p[0] - sx) * a; sy += (p[1] - sy) * a
        lastPressure += (pressure - lastPressure) * a
        r.add(sx, sy, lastPressure)
    }

    private fun end(e: MotionEvent) {
        val r = renderer
        when {
            r != null -> {
                // The steadied line catches up with the finger.
                if (st.stabilizer > 0) repeat(12) {
                    sx += (lastRawX - sx) * 0.45f; sy += (lastRawY - sy) * 0.45f
                    r.add(sx, sy, lastPressure)
                }
                commitStroke()
            }
            moving -> {
                moving = false
                if (abs(moveDx) >= 0.5f || abs(moveDy) >= 0.5f) moveLayer(moveDx, moveDy)
                invalidate()
            }
            st.tool == Tool.PICK -> {
                val p = toPicture(e.x, e.y); pick(p[0], p[1])
                st.useColor(st.color)
                st.pickReturn?.let { st.tool = it; st.pickReturn = null }
            }
            st.tool == Tool.FILL && tap -> { val p = toPicture(e.x, e.y); fill(p[0].toInt(), p[1].toInt()) }
        }
    }

    private fun cancelTool() {
        renderer = null
        tiles.clear()
        moving = false
        invalidate()
    }

    private fun commitStroke() {
        renderer = null
        val b = Rect(tiles.bounds)
        if (!b.isEmpty) {
            setupStrokePaint(strokeTool, strokeOpacity)
            painting.paintOn(b) { c -> tiles.drawTo(c, strokePaint) }
        }
        tiles.clear()
        invalidate()
    }

    private fun moveLayer(dx: Float, dy: Float) {
        val l = painting.layer
        val all = Rect(0, 0, painting.w, painting.h)
        val copy = l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        painting.paintOn(all, l) { c ->
            l.bitmap.eraseColor(0)
            c.drawBitmap(copy, Math.round(dx).toFloat(), Math.round(dy).toFloat(), null)
        }
    }

    private fun pick(x: Float, y: Float) {
        painting.colorAt(x.toInt(), y.toInt())?.let { st.useColor(it, remember = false) }
    }

    private fun fill(x: Int, y: Int) {
        val p = painting
        if (x !in 0 until p.w || y !in 0 until p.h) return
        val l = p.layer
        if (!l.props.visible) { toast("This layer is hidden", "Ta warstwa jest ukryta"); return }
        st.busy = true
        val all = st.fillAll
        val list = p.layers.toList()
        val tol = st.tolerance
        val color = st.color
        val opacity = st.opacity
        val lock = l.props.lockAlpha
        Works.io.execute {
            val found = runCatching {
                val px = IntArray(p.w * p.h)
                if (all) p.render(1f, false, list).getPixels(px, 0, p.w, 0, 0, p.w, p.h)
                else synchronized(p.lock) { l.bitmap.getPixels(px, 0, p.w, 0, 0, p.w, p.h) }
                Fill.area(px, p.w, p.h, x, y, tol, grow = 1)
            }.getOrNull()
            main.post {
                st.busy = false
                if (found == null) return@post
                val (mask, r) = found
                val fp = Paint().apply {
                    this.color = color; alpha = (opacity * 255).toInt()
                    if (lock) xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
                }
                p.paintOn(Rect(r), l) { c -> c.drawBitmap(mask, r.left.toFloat(), r.top.toFloat(), fp) }
            }
        }
    }

    private fun toast(en: String, pl: String) =
        Toast.makeText(context, if (java.util.Locale.getDefault().language == "pl") pl else en, Toast.LENGTH_SHORT).show()
}
