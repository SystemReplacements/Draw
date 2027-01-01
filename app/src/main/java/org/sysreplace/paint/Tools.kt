package org.sysreplace.paint

import android.content.Context
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.sysreplace.common.SRSettings

enum class Tool(val en: String, val pl: String) {
    BRUSH("Brush", "Pędzel"),
    ERASER("Eraser", "Gumka"),
    FILL("Fill", "Wypełnienie"),
    MOVE("Move layer", "Przesuń warstwę"),
    PICK("Eyedropper", "Pipeta"),
}

/**
 * What the editor is set to: the tool, the brush, the color, and each brush's own size and opacity
 * (the brush and the eraser remember theirs separately). Kept between sessions.
 */
class EditorState(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("tools", Context.MODE_PRIVATE)

    var tool by mutableStateOf(Tool.BRUSH)
    /** The tool to go back to after the eyedropper from the side button picks a color. */
    var pickReturn: Tool? = null
    var brush by mutableStateOf(BrushType.of(prefs.getString("brush", null)))
        private set
    var eraser by mutableStateOf(BrushType.of(prefs.getString("eraser", BrushType.PEN.id)))
        private set
    var color by mutableIntStateOf(prefs.getInt("color", Color.BLACK))
        private set
    /** 0 (off) to 10: how much the line is steadied, at the cost of trailing behind the finger. */
    var stabilizer by mutableIntStateOf(prefs.getInt("stabilizer", 2))
        private set
    var tolerance by mutableIntStateOf(prefs.getInt("tolerance", 32))
        private set
    /** Fill looks at every layer (the lines can be on another layer), or only the current one. */
    var fillAll by mutableStateOf(prefs.getBoolean("fill_all", true))
        private set
    /** A fill or an effect is being worked out. */
    var busy by mutableStateOf(false)
    val recent = mutableStateListOf<Int>().apply {
        prefs.getString("recent", null)?.split(',')?.mapNotNull { it.toLongOrNull()?.toInt() }?.let { addAll(it) }
    }

    private val sizes = mutableStateMapOf<String, Float>()
    private val opacities = mutableStateMapOf<String, Float>()

    val pressure get() = SRSettings.bool("pt_pressure", true)
    val gestures get() = SRSettings.bool("pt_gestures", true)

    /** The brush the current tool draws with. */
    val active: BrushType get() = if (tool == Tool.ERASER) eraser else brush
    private val key get() = when (tool) { Tool.ERASER -> "e_${eraser.id}"; Tool.FILL -> "fill"; else -> "b_${brush.id}" }

    var size: Float
        get() = sizes[key] ?: prefs.getFloat("size_$key", active.size)
        set(v) { val k = key; sizes[k] = v; prefs.edit().putFloat("size_$k", v).apply() }
    var opacity: Float
        get() = opacities[key] ?: prefs.getFloat("opacity_$key", if (tool == Tool.BRUSH) brush.opacity else 1f)
        set(v) { val k = key; opacities[k] = v; prefs.edit().putFloat("opacity_$k", v).apply() }

    fun pick(b: BrushType) {
        if (tool == Tool.ERASER) { eraser = b; prefs.edit().putString("eraser", b.id).apply() }
        else { brush = b; prefs.edit().putString("brush", b.id).apply(); if (tool != Tool.BRUSH) tool = Tool.BRUSH }
    }

    fun useColor(c: Int, remember: Boolean = true) {
        color = c or 0xFF000000.toInt()
        prefs.edit().putInt("color", color).apply()
        if (remember) {
            recent.remove(color); recent.add(0, color)
            while (recent.size > 16) recent.removeAt(recent.lastIndex)
            prefs.edit().putString("recent", recent.joinToString(",") { (it.toLong() and 0xFFFFFFFFL).toString() }).apply()
        }
    }

    fun changeStabilizer(v: Int) { stabilizer = v; prefs.edit().putInt("stabilizer", v).apply() }
    fun changeTolerance(v: Int) { tolerance = v; prefs.edit().putInt("tolerance", v).apply() }
    fun changeFillAll(v: Boolean) { fillAll = v; prefs.edit().putBoolean("fill_all", v).apply() }
}
