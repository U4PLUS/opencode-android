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

private fun colorBlend(from: Int, to: Int, fraction: Float): Int {
    val f = fraction.coerceIn(0f, 1f)
    val a = (((from ushr 24) and 0xFF) * (1f - f) + ((to ushr 24) and 0xFF) * f).toInt()
    val r = (((from ushr 16) and 0xFF) * (1f - f) + ((to ushr 16) and 0xFF) * f).toInt()
    val g = (((from ushr 8) and 0xFF) * (1f - f) + ((to ushr 8) and 0xFF) * f).toInt()
    val b = (((from and 0xFF)) * (1f - f) + (to and 0xFF) * f).toInt()
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

fun colorLuminance(color: Int): Double {
    val r = ((color ushr 16) and 0xFF) / 255.0
    val g = ((color ushr 8) and 0xFF) / 255.0
    val b = (color and 0xFF) / 255.0
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

private fun readableOn(background: Int): Int =
    if (colorLuminance(background) > 0.55) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()

private fun readableAccentOn(background: Int, accent: Int): Int =
    if (kotlin.math.abs(colorLuminance(background) - colorLuminance(accent)) > 0.35) accent
    else readableOn(background)

/**
 * Colours shared by the native Material shell and the setup/startup screens.
 * The defaults match OpenCode's neutral oc-2 theme; when the local OpenCode page
 * reports its CSS theme tokens, [fromTheme] fills in the detected palette.
 */
data class Palette(
    val dark: Boolean,
    val bg: Int,
    val surface: Int,
    val surfaceAlt: Int,
    val border: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val onAccent: Int,
    val accentContainer: Int,
    val onAccentContainer: Int,
    val warning: Int,
    val danger: Int,
    val onDanger: Int
) {
    constructor(dark: Boolean) : this(
        dark = dark,
        bg = if (dark) 0xFF101010.toInt() else 0xFFF8F8F8.toInt(),
        surface = if (dark) 0xFF161616.toInt() else 0xFFFCFCFC.toInt(),
        surfaceAlt = if (dark) 0xFF1E1E1E.toInt() else 0xFFF3F3F3.toInt(),
        border = if (dark) 0xFF282828.toInt() else 0xFFE5E5E5.toInt(),
        text = if (dark) 0xFFEDEDED.toInt() else 0xFF171717.toInt(),
        muted = if (dark) 0xFF9B9B9B.toInt() else 0xFF6F6F6F.toInt(),
        accent = if (dark) 0xFF9CC2FF.toInt() else 0xFF034CFF.toInt(),
        onAccent = if (dark) 0xFF0A1020.toInt() else 0xFFFFFFFF.toInt(),
        accentContainer = if (dark) 0xFF22344F.toInt() else 0xFFDCE5FF.toInt(),
        onAccentContainer = if (dark) 0xFF9CC2FF.toInt() else 0xFF034CFF.toInt(),
        warning = if (dark) 0xFFE3B341.toInt() else 0xFF8A5A00.toInt(),
        danger = if (dark) 0xFFFFB4AB.toInt() else 0xFFB3261E.toInt(),
        onDanger = if (dark) 0xFF5C0A04.toInt() else 0xFFFFFFFF.toInt()
    )

    companion object {
        fun fromTheme(
            dark: Boolean,
            bg: Int? = null,
            surface: Int? = null,
            surfaceAlt: Int? = null,
            border: Int? = null,
            text: Int? = null,
            muted: Int? = null,
            accent: Int? = null,
            danger: Int? = null
        ): Palette {
            val base = Palette(dark)
            val pBg = bg ?: base.bg
            val pSurface = surface ?: base.surface
            val pSurfaceAlt = surfaceAlt
                ?: colorBlend(pBg, if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(), if (dark) 0.07f else 0.04f)
            val pText = text ?: base.text
            val pMuted = muted ?: colorBlend(pText, pBg, 0.38f)
            val pBorder = border ?: colorBlend(pBg, pText, 0.14f)
            val pAccent = accent ?: base.accent
            val pDanger = danger ?: base.danger
            val pAccentContainer = colorBlend(pAccent, pSurface, 0.20f)
            return Palette(
                dark = dark,
                bg = pBg,
                surface = pSurface,
                surfaceAlt = pSurfaceAlt,
                border = pBorder,
                text = pText,
                muted = pMuted,
                accent = pAccent,
                onAccent = readableOn(pAccent),
                accentContainer = pAccentContainer,
                onAccentContainer = readableAccentOn(pAccentContainer, pAccent),
                warning = base.warning,
                danger = pDanger,
                onDanger = readableOn(pDanger)
            )
        }
    }
}

object ThemeStore {
    private const val PREFS = "ui"
    private const val KEY_DARK = "dark"
    private const val KEY_BG = "bg"
    private const val KEY_SURFACE = "surface"
    private const val KEY_SURFACE_ALT = "surface_alt"
    private const val KEY_BORDER = "border"
    private const val KEY_TEXT = "text"
    private const val KEY_MUTED = "muted"
    private const val KEY_ACCENT = "accent"
    private const val KEY_ON_ACCENT = "on_accent"
    private const val KEY_ACCENT_CONTAINER = "accent_container"
    private const val KEY_ON_ACCENT_CONTAINER = "on_accent_container"
    private const val KEY_WARNING = "warning"
    private const val KEY_DANGER = "danger"
    private const val KEY_ON_DANGER = "on_danger"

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

    fun palette(context: Context): Palette {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dark = isDark(context)
        val base = Palette(dark)
        if (!prefs.contains(KEY_BG)) return base
        return Palette(
            dark = dark,
            bg = prefs.getInt(KEY_BG, base.bg),
            surface = prefs.getInt(KEY_SURFACE, base.surface),
            surfaceAlt = prefs.getInt(KEY_SURFACE_ALT, base.surfaceAlt),
            border = prefs.getInt(KEY_BORDER, base.border),
            text = prefs.getInt(KEY_TEXT, base.text),
            muted = prefs.getInt(KEY_MUTED, base.muted),
            accent = prefs.getInt(KEY_ACCENT, base.accent),
            onAccent = prefs.getInt(KEY_ON_ACCENT, base.onAccent),
            accentContainer = prefs.getInt(KEY_ACCENT_CONTAINER, base.accentContainer),
            onAccentContainer = prefs.getInt(KEY_ON_ACCENT_CONTAINER, base.onAccentContainer),
            warning = prefs.getInt(KEY_WARNING, base.warning),
            danger = prefs.getInt(KEY_DANGER, base.danger),
            onDanger = prefs.getInt(KEY_ON_DANGER, base.onDanger)
        )
    }

    fun save(context: Context, palette: Palette) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DARK, palette.dark)
            .putInt(KEY_BG, palette.bg)
            .putInt(KEY_SURFACE, palette.surface)
            .putInt(KEY_SURFACE_ALT, palette.surfaceAlt)
            .putInt(KEY_BORDER, palette.border)
            .putInt(KEY_TEXT, palette.text)
            .putInt(KEY_MUTED, palette.muted)
            .putInt(KEY_ACCENT, palette.accent)
            .putInt(KEY_ON_ACCENT, palette.onAccent)
            .putInt(KEY_ACCENT_CONTAINER, palette.accentContainer)
            .putInt(KEY_ON_ACCENT_CONTAINER, palette.onAccentContainer)
            .putInt(KEY_WARNING, palette.warning)
            .putInt(KEY_DANGER, palette.danger)
            .putInt(KEY_ON_DANGER, palette.onDanger)
            .apply()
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
