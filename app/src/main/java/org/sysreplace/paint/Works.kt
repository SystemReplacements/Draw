package org.sysreplace.paint

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** One saved painting in the gallery. */
data class Work(val id: String, val w: Int, val h: Int, val layers: Int, val modified: Long, val thumb: File)

/**
 * The paintings, each in its own folder under files/works/<id>/: work.json (size, paper, layers and their
 * settings), one PNG per layer, and thumb.png for the gallery. Saving writes only the layers that changed,
 * each through a temporary file, so a painting is never left half written.
 */
object Works {
    /** One thread for all saving and loading, so they happen in order. */
    val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** The painting that is open in the editor, kept while the app runs. */
    var open: Painting? = null

    private fun root(ctx: Context) = File(ctx.filesDir, "works").apply { mkdirs() }
    private fun dir(ctx: Context, id: String) = File(root(ctx), id)

    fun list(ctx: Context): List<Work> = root(ctx).listFiles().orEmpty().mapNotNull { d ->
        runCatching {
            val meta = File(d, "work.json")
            val j = JSONObject(meta.readText())
            Work(d.name, j.getInt("w"), j.getInt("h"), j.getJSONArray("layers").length(), meta.lastModified(), File(d, "thumb.png"))
        }.getOrNull()
    }.sortedByDescending { it.modified }

    fun create(w: Int, h: Int, paper: Int, layerName: String): Painting {
        val p = Painting(System.currentTimeMillis().toString(36), w, h)
        p.paper = paper
        p.layers += p.blankLayer(layerName)
        return p
    }

    fun load(ctx: Context, id: String): Painting {
        val d = dir(ctx, id)
        val j = JSONObject(File(d, "work.json").readText())
        val p = Painting(id, j.getInt("w"), j.getInt("h"))
        p.paper = j.optInt("paper", Color.WHITE)
        val arr = j.getJSONArray("layers")
        val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val lid = o.getLong("id")
            var bmp = BitmapFactory.decodeFile(File(d, "layer_$lid.png").path, opts)
            if (bmp == null || bmp.width != p.w || bmp.height != p.h || !bmp.isMutable) {
                val fresh = Bitmap.createBitmap(p.w, p.h, Bitmap.Config.ARGB_8888)
                bmp?.let { Canvas(fresh).drawBitmap(it, 0f, 0f, null) }
                bmp = fresh
            }
            p.layers += Layer(lid, LayerProps(o.optString("name", "Layer ${i + 1}"), o.optBoolean("visible", true),
                o.optDouble("opacity", 1.0).toFloat(), Blend.of(o.optString("blend")), o.optBoolean("lockAlpha")), bmp).apply { dirty = false }
        }
        if (p.layers.isEmpty()) p.layers += p.blankLayer("Layer 1")
        p.current = j.optInt("current", p.layers.lastIndex).coerceIn(0, p.layers.lastIndex)
        p.nextId = p.layers.maxOf { it.id } + 1
        p.metaDirty = false
        return p
    }

    /**
     * Saves [p] on the saving thread. The list of layers and their settings is read now (on the main
     * thread); each layer's pixels are read there while holding the painting's lock, so a stroke that
     * ends meanwhile waits for that one layer. [then] runs on the main thread afterwards.
     */
    fun save(ctx: Context, p: Painting, then: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        val layers = p.layers.toList()
        val paper = p.paper
        val changed = p.metaDirty || layers.any { it.dirty }
        val meta = JSONObject().apply {
            put("w", p.w); put("h", p.h); put("paper", p.paper); put("current", p.current)
            put("layers", JSONArray().apply {
                layers.forEach { l ->
                    put(JSONObject().apply {
                        put("id", l.id); put("name", l.props.name); put("visible", l.props.visible)
                        put("opacity", l.props.opacity.toDouble()); put("blend", l.props.blend.id); put("lockAlpha", l.props.lockAlpha)
                    })
                }
            })
        }
        p.metaDirty = false
        io.execute {
            if (changed) runCatching {
                val d = dir(app, p.id).apply { mkdirs() }
                for (l in layers) {
                    val f = File(d, "layer_${l.id}.png")
                    if (!l.dirty && f.exists()) continue
                    val tmp = File(d, "layer_${l.id}.tmp")
                    synchronized(p.lock) {
                        l.dirty = false
                        tmp.outputStream().use { l.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    tmp.renameTo(f)
                }
                p.render(min(1f, 480f / max(p.w, p.h)), true, layers, paper).let { t ->
                    val tmp = File(d, "thumb.tmp")
                    tmp.outputStream().use { t.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    tmp.renameTo(File(d, "thumb.png"))
                }
                val tmp = File(d, "work.json.tmp")
                tmp.writeText(meta.toString())
                tmp.renameTo(File(d, "work.json"))
                // Layers that were deleted.
                val keep = layers.map { "layer_${it.id}.png" }.toSet()
                d.listFiles().orEmpty().filter { it.name.startsWith("layer_") && it.name !in keep }.forEach { it.delete() }
            }
            if (then != null) main.post(then)
        }
    }

    fun delete(ctx: Context, id: String, then: () -> Unit) {
        val app = ctx.applicationContext
        io.execute { dir(app, id).deleteRecursively(); main.post(then) }
    }

    fun duplicate(ctx: Context, id: String, then: () -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            runCatching { dir(app, id).copyRecursively(dir(app, System.currentTimeMillis().toString(36))) }
            main.post(then)
        }
    }

    /**
     * Saves the finished picture as a PNG into Pictures/Paint (Android 8 and 9 need the storage permission
     * for that). [done] says whether it worked.
     */
    fun export(ctx: Context, p: Painting, transparent: Boolean, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        val name = "Paint_${p.id}_${System.currentTimeMillis() / 1000}.png"
        val layers = p.layers.toList(); val paper = p.paper
        io.execute {
            val ok = runCatching {
                val bmp = p.render(1f, !transparent, layers, paper)
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Paint")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val r = app.contentResolver
                    val uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("no uri")
                    r.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    r.update(uri, values, null, null)
                } else {
                    @Suppress("DEPRECATION")
                    val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Paint").apply { mkdirs() }
                    val f = File(d, name)
                    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    @Suppress("DEPRECATION")
                    app.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(f)))
                }
            }.isSuccess
            main.post { done(ok) }
        }
    }

    /** A picture from the phone, fitted inside the painting, as a new layer's pixels. */
    fun importImage(ctx: Context, uri: Uri, w: Int, h: Int): Bitmap? = runCatching {
        val r = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= w || bounds.outHeight / (sample * 2) >= h) sample *= 2
        val src = r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: return null
        val s = min(w.toFloat() / src.width, h.toFloat() / src.height).coerceAtMost(1f)
        val dw = src.width * s; val dh = src.height * s
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            val c = Canvas(it)
            c.translate((w - dw) / 2, (h - dh) / 2); c.scale(s, s)
            c.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }.getOrNull()
}
