package com.u4plus.opencode

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Holds the TextInputLayout + input of a Material 3 outlined field. */
class MaterialField(val layout: TextInputLayout, val edit: TextInputEditText) {
    fun text(): String = edit.text?.toString() ?: ""
}

fun Context.materialField(
    palette: Palette,
    hint: String,
    initial: String = "",
    password: Boolean = false,
    uri: Boolean = false
): MaterialField {
    val stroke = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(palette.accent, palette.border)
    )
    val layout = TextInputLayout(this).apply {
        this.hint = hint
        setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE)
        setBoxBackgroundColor(palette.surfaceAlt)
        setBoxStrokeColorStateList(stroke)
        setBoxStrokeWidth(dp(1))
        setBoxStrokeWidthFocused(dp(2))
        setHintTextColor(ColorStateList.valueOf(palette.muted))
        val r = dp(14).toFloat()
        setBoxCornerRadii(r, r, r, r)
        setEndIconTintList(ColorStateList.valueOf(palette.muted))
        if (password) setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE)
    }
    val edit = TextInputEditText(this).apply {
        setTextColor(palette.text)
        setHintTextColor(palette.muted)
        textSize = 14f
        isSingleLine = true
        inputType = if (password) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT or
                (if (uri) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_NULL)
        }
        if (initial.isNotEmpty()) setText(initial)
    }
    layout.addView(
        edit,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    )
    return MaterialField(layout, edit)
}

fun Context.materialCard(
    palette: Palette,
    radius: Int = 24,
    fill: Int = palette.surface,
    padding: Int = 20,
    elevation: Float = 0f
): MaterialCardView = MaterialCardView(this).apply {
    setCardBackgroundColor(fill)
    setStrokeColor(palette.border)
    setStrokeWidth(dp(1))
    setRadius(dp(radius).toFloat())
    setCardElevation(elevation * resources.displayMetrics.density)
    setContentPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    isClickable = false
    isFocusable = false
}

enum class ButtonStyle { FILLED, TONAL, OUTLINED, TEXT }

fun Context.materialButton(
    text: String,
    palette: Palette,
    style: ButtonStyle = ButtonStyle.FILLED,
    onClick: () -> Unit
): MaterialButton = MaterialButton(this).apply {
    this.text = text
    setAllCaps(false)
    textSize = 14f
    gravity = Gravity.CENTER
    setCornerRadius(dp(14))
    insetTop = 0
    insetBottom = 0
    minHeight = dp(48)
    minWidth = 0
    setPadding(dp(16), 0, dp(16), 0)
    stateListAnimator = null
    elevation = 0f
    when (style) {
        ButtonStyle.FILLED -> {
            backgroundTintList = ColorStateList.valueOf(palette.accent)
            setTextColor(palette.onAccent)
        }
        ButtonStyle.TONAL -> {
            backgroundTintList = ColorStateList.valueOf(palette.accentContainer)
            setTextColor(palette.onAccentContainer)
        }
        ButtonStyle.OUTLINED -> {
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            setTextColor(palette.text)
            strokeWidth = dp(1)
            strokeColor = ColorStateList.valueOf(palette.border)
        }
        ButtonStyle.TEXT -> {
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            setTextColor(palette.accent)
        }
    }
    rippleColor = ColorStateList.valueOf(
        withAlpha(
            if (style == ButtonStyle.FILLED) palette.onAccent else palette.accent,
            48
        )
    )
    setOnClickListener { onClick() }
}

/** Circular/rounded brand mark used as a small visual anchor on cards. */
fun Context.brandBadge(
    mark: String,
    palette: Palette,
    sizeDp: Int = 56,
    accent: Boolean = true
): TextView = TextView(this).apply {
    text = mark
    gravity = Gravity.CENTER
    setTextColor(if (accent) palette.onAccentContainer else palette.accent)
    textSize = if (sizeDp >= 56) 22f else 16f
    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    background = rounded(
        if (accent) palette.accentContainer else withAlpha(palette.accent, 24),
        dp(sizeDp / 2)
    )
}

/** Small uppercase section label used inside Material cards. */
fun Context.sectionTitle(text: String, palette: Palette): TextView = TextView(this).apply {
    this.text = text
    setTextColor(palette.muted)
    textSize = 11f
    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    letterSpacing = 0.08f
}

fun Context.materialDialog(): MaterialAlertDialogBuilder = MaterialAlertDialogBuilder(this)
