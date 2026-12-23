package com.u4plus.opencode

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.widget.TextView
import androidx.core.view.WindowCompat

/** Colours shared by the native Material shell and the setup/startup screens. */
data class Palette(val dark: Boolean) {
    val bg: Int = if (dark) 0xFF0D1410.toInt() else 0xFFF3F7F4.toInt()
    val surface: Int = if (dark) 0xFF16211B.toInt() else 0xFFFFFFFF.toInt()
    val surfaceAlt: Int = if (dark) 0xFF202E26.toInt() else 0xFFE8F1EB.toInt()
    val border: Int = if (dark) 0xFF2D4035.toInt() else 0xFFD0E0D5.toInt()
    val text: Int = if (dark) 0xFFE7F1EA.toInt() else 0xFF15211A.toInt()
    val muted: Int = if (dark) 0xFF9BB0A2.toInt() else 0xFF5A6D61.toInt()
    val accent: Int = if (dark) 0xFF7EE787.toInt() else 0xFF197A46.toInt()
    val onAccent: Int = if (dark) 0xFF06220E.toInt() else 0xFFFFFFFF.toInt()
    val accentContainer: Int = if (dark) 0xFF1D3D2A.toInt() else 0xFFCDEFDA.toInt()
    val onAccentContainer: Int = if (dark) 0xFFB9F5C9.toInt() else 0xFF052E18.toInt()
    val warning: Int = if (dark) 0xFFE3B341.toInt() else 0xFF8A5A00.toInt()
    val danger: Int = if (dark) 0xFFFFB4AB.toInt() else 0xFFB3261E.toInt()
    val onDanger: Int = if (dark) 0xFF5C0A04.toInt() else 0xFFFFFFFF.toInt()
}

object ThemeStore {
    private const val PREFS = "ui"
    private const val KEY_DARK = "dark"

    fun isDark(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_DARK)) return prefs.getBoolean(KEY_DARK, true)
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    fun save(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DARK, dark).apply()
    }
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun withAlpha(color: Int, alpha: Int): Int =
    (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

fun rounded(fill: Int, radius: Int, stroke: Int? = null, strokeWidth: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius.toFloat()
        setColor(fill)
        if (stroke != null && strokeWidth > 0) setStroke(strokeWidth, stroke)
    }

fun ripple(
    fill: Int,
    radius: Int,
    rippleColor: Int,
    stroke: Int? = null,
    strokeWidth: Int = 0
): RippleDrawable {
    val content = rounded(fill, radius, stroke, strokeWidth)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, content)
}

fun Context.label(
    text: String,
    sizeSp: Float,
    color: Int,
    medium: Boolean = false
): TextView = TextView(this).apply {
    this.text = text
    setTextColor(color)
    textSize = sizeSp
    includeFontPadding = false
    if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun Activity.applyBars(p: Palette) {
    window.statusBarColor = p.bg
    window.navigationBarColor = p.bg
    if (Build.VERSION.SDK_INT >= 29) {
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
    }
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.isAppearanceLightStatusBars = !p.dark
    controller.isAppearanceLightNavigationBars = !p.dark
}
