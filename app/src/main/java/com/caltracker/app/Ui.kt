package com.caltracker.app

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
const val AUTO = -3
val WARN = 0xFFE0861A.toInt()

object P {
    var dark = false; var bg = 0; var surface = 0; var text = 0; var sub = 0; var line = 0; var accent = 0
    val presets = listOf("Classic" to 0xFF2E7D6B.toInt(), "Ocean" to 0xFF1976D2.toInt(), "Forest" to 0xFF388E3C.toInt(),
        "Sunset" to 0xFFE65100.toInt(), "Plum" to 0xFF7B1FA2.toInt(), "Amoled (black)" to 0xFF4DB6AC.toInt())
    fun load(c: Context) {
        val s = Prefs.get(c); val mode = s.getInt("mode", 0); val pre = s.getInt("preset", 0).coerceIn(0, presets.size - 1)
        val sys = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        dark = pre == 5 || mode == 2 || (mode == 0 && sys)
        if (pre == 5) { bg = 0xFF000000.toInt(); surface = 0xFF101010.toInt() }
        else if (dark) { bg = 0xFF121315.toInt(); surface = 0xFF1C1E21.toInt() }
        else { bg = 0xFFF4F5F7.toInt(); surface = Color.WHITE }
        text = if (dark) 0xFFE8EAED.toInt() else 0xFF1B1D1F.toInt()
        sub = if (dark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
        line = if (dark) 0xFF2E3135.toInt() else 0xFFDADDE1.toInt()
        val custom = s.getInt("accent", 0); accent = if (custom != 0) custom else presets[pre].second
    }
}

class Flow(c: Context) : ViewGroup(c) {
    private val gap = (6 * c.resources.displayMetrics.density).toInt()
    override fun onMeasure(w: Int, h: Int) {
        val maxW = MeasureSpec.getSize(w); var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            v.measure(ViewGroup.getChildMeasureSpec(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), 0, v.layoutParams.width),
                ViewGroup.getChildMeasureSpec(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), 0, v.layoutParams.height))
            if (x > 0 && x + v.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            x += v.measuredWidth + gap; rowH = maxOf(rowH, v.measuredHeight)
        }
        setMeasuredDimension(maxW, y + rowH)
    }
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l; var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (x > 0 && x + v.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight); x += v.measuredWidth + gap; rowH = maxOf(rowH, v.measuredHeight)
        }
    }
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.shape(color: Int, r: Int = 12, stroke: Int = 0, sc: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(r).toFloat(); if (stroke > 0) setStroke(dp(stroke), sc)
}
fun Context.tv(t: String, size: Float = 15f, color: Int = P.text, bold: Boolean = false) = TextView(this).apply {
    text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
}
fun Context.chip(t: String, color: Int, on: Boolean, f: () -> Unit) = TextView(this).apply {
    text = t; textSize = 14f; setPadding(dp(14), dp(8), dp(14), dp(8)); gravity = Gravity.CENTER
    setTextColor(if (on) Color.WHITE else color); background = shape(if (on) color else Color.TRANSPARENT, 20, 1, color)
    setOnClickListener { f() }
}
fun Context.btn(t: String, filled: Boolean = true, f: () -> Unit) = TextView(this).apply {
    text = t; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10))
    setTextColor(if (filled) Color.WHITE else P.accent); background = shape(if (filled) P.accent else Color.TRANSPARENT, 12, if (filled) 0 else 1, P.accent)
    setOnClickListener { f() }
}
fun Context.icon(res: Int, tint: Int, pad: Int = 6) = ImageView(this).apply {
    setImageResource(res); imageTintList = ColorStateList.valueOf(tint); setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
}
fun Context.hbox() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
fun Context.vbox() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.card() = vbox().apply { setPadding(dp(16), dp(14), dp(16), dp(14)); background = shape(P.surface, 16, 1, P.line) }

fun LinearLayout.add(v: View, w: Int = AUTO, h: Int = WRAP, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0, wt: Float = 0f): View {
    val ww = if (w != AUTO) w else if (orientation == LinearLayout.HORIZONTAL) WRAP else MATCH
    v.layoutParams = LinearLayout.LayoutParams(ww, h, wt).also { it.setMargins(context.dp(l), context.dp(t), context.dp(r), context.dp(b)) }
    addView(v); return v
}

fun Context.dialogTheme() = if (P.dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
fun Context.dlg() = AlertDialog.Builder(this, dialogTheme())
fun Context.confirm(msg: String, ok: String = "OK", f: () -> Unit) { dlg().setMessage(msg).setPositiveButton(ok) { _, _ -> f() }.setNegativeButton("Cancel", null).show() }
fun Context.choose(title: String, items: List<String>, f: (Int) -> Unit) { dlg().setTitle(title).setItems(items.toTypedArray()) { _, i -> f(i) }.show() }

/** Generic form dialog. onOk returns true to close the dialog. */
fun Context.form(title: String, ok: String = "Save", neutral: String? = null, onNeutral: (() -> Unit)? = null, build: LinearLayout.() -> Unit, onOk: () -> Boolean) {
    val box = vbox().apply { setPadding(dp(20), dp(8), dp(20), dp(8)); build() }
    val b = dlg().setTitle(title).setView(ScrollView(this).apply { addView(box) }).setPositiveButton(ok, null).setNegativeButton("Cancel", null)
    if (neutral != null) b.setNeutralButton(neutral) { _, _ -> onNeutral?.invoke() }
    val d = b.create()
    d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (onOk()) d.dismiss() } }
    d.show()
}

val SWATCHES = listOf(0xFF2E7D6B, 0xFF1976D2, 0xFF388E3C, 0xFFE65100, 0xFF7B1FA2, 0xFFD64545, 0xFF2E9E5B, 0xFF3F7CD8, 0xFFF9A825, 0xFF8A94A6,
    0xFFC2185B, 0xFF00838F, 0xFF5D4037, 0xFF455A64, 0xFF000000, 0xFFFFFFFF, 0xFFFFE0B2, 0xFFC8E6C9, 0xFFBBDEFB, 0xFFE1BEE7).map { it.toInt() }

fun Context.pickColor(cur: Int, f: (Int) -> Unit) {
    lateinit var d: AlertDialog
    val fl = Flow(this)
    for (c in SWATCHES) fl.addView(View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(dp(1), P.line) }
        layoutParams = ViewGroup.LayoutParams(dp(40), dp(40)); setOnClickListener { f(c); d.dismiss() }
    })
    val hex = EditText(this).apply { hint = "Custom hex, e.g. #FF8800"; setSingleLine() }
    val box = vbox().apply { setPadding(dp(20), dp(12), dp(20), 0); addView(fl); addView(hex) }
    d = dlg().setTitle("Choose color").setView(box).setPositiveButton("Use hex") { _, _ ->
        try { val s = hex.text.toString().trim(); f(Color.parseColor(if (s.startsWith("#")) s else "#$s")) }
        catch (e: Exception) { Toast.makeText(this, "Invalid color", Toast.LENGTH_SHORT).show() }
    }.setNegativeButton("Cancel", null).create()
    d.show()
}
