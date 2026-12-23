package com.u4plus.opencode

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Termux-style two-row key bar. Every key has the same width so the grid stays even,
 * and presses animate (scale + highlight) the way Termux's own extra-keys row does.
 */
class ExtraKeysBar(context: Context, initialPalette: Palette) : LinearLayout(context) {

    interface Listener {
        fun onExtraKey(text: String)
        fun onCtrlStateChanged(active: Boolean)
        fun onAltStateChanged(active: Boolean)
        fun onShiftStateChanged(active: Boolean)
        fun onKeyboardToggle()
    }

    var listener: Listener? = null

    private var palette: Palette = initialPalette
    private val keyViews = mutableListOf<Pair<TextView, Key>>()
    private var ctrlActive = false
    private var altActive = false
    private var shiftActive = false

    private lateinit var ctrlKey: TextView
    private lateinit var altKey: TextView
    private lateinit var shiftKey: TextView

    private class Key(
        val label: String,
        val send: String = "",
        val toggle: Toggle? = null
    )

    private enum class Toggle { CTRL, ALT, SHIFT }

    companion object {
        private const val KEY_HEIGHT_DP = 40
        private const val GAP_DP = 3
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(palette.surface)
        isFocusable = false
        isFocusableInTouchMode = false
        setPadding(dp(GAP_DP), dp(GAP_DP), dp(GAP_DP), dp(GAP_DP))

        val row1 = listOf(
            Key("ESC", "\u001b"),
            Key("TAB", "\t"),
            Key("CTRL", toggle = Toggle.CTRL),
            Key("ALT", toggle = Toggle.ALT),
            Key("-", "-"),
            Key("↑", "\u001b[A"),
            Key("⏎", "\r")
        )
        val row2 = listOf(
            Key("INS", "\u001b[2~"),
            Key("END", "\u001b[F"),
            Key("SHIFT", toggle = Toggle.SHIFT),
            Key(":", ":"),
            Key("←", "\u001b[D"),
            Key("↓", "\u001b[B"),
            Key("→", "\u001b[C")
        )
        addRow(row1)
        addRow(row2)
    }

    private fun addRow(keys: List<Key>) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            isFocusable = false
        }
        for (key in keys) {
            val view = makeKey(key)
            val params = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            params.setMargins(dp(GAP_DP), dp(GAP_DP), dp(GAP_DP), dp(GAP_DP))
            row.addView(view, params)
        }
        addView(
            row,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(KEY_HEIGHT_DP))
        )
    }

    private fun makeKey(key: Key): TextView {
        val view = TextView(context).apply {
            text = key.label
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(palette.text)
            isFocusable = false
            isClickable = true
            background = keyBackground(palette.surfaceAlt, palette.border, palette.text)
            setOnTouchListener { v, event -> handleTouch(v, event, key) }
        }
        when (key.toggle) {
            Toggle.CTRL -> ctrlKey = view
            Toggle.ALT -> altKey = view
            Toggle.SHIFT -> shiftKey = view
            null -> {}
        }
        keyViews += view to key
        return view
    }

    fun updatePalette(newPalette: Palette) {
        palette = newPalette
        setBackgroundColor(palette.surface)
        keyViews.forEach { (view, key) ->
            view.setTextColor(idleText(key))
            view.background = keyBackground(idleFill(key), palette.border, idleText(key))
        }
    }

    private fun keyBackground(fill: Int, stroke: Int, textColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(7).toFloat()
            setColor(fill)
            setStroke(dp(1), stroke and 0x33FFFFFF)
        }

    private fun handleTouch(view: View, event: MotionEvent, key: Key): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.background = keyBackground(palette.surfaceAlt, palette.border, palette.accent)
                view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(60).start()
            }
            MotionEvent.ACTION_UP -> {
                releaseLook(view, key)
                if (key.toggle == null) {
                    listener?.onExtraKey(key.send)
                } else {
                    toggle(key.toggle)
                }
                view.performClick()
            }
            MotionEvent.ACTION_CANCEL -> releaseLook(view, key)
        }
        return true
    }

    private fun releaseLook(view: View, key: Key) {
        view.animate().scaleX(1f).scaleY(1f).setDuration(60).start()
        view.background = keyBackground(idleFill(key), palette.border, idleText(key))
    }

    private fun idleFill(key: Key): Int = when (key.toggle) {
        Toggle.CTRL -> if (ctrlActive) palette.surfaceAlt else palette.surface
        Toggle.ALT -> if (altActive) palette.surfaceAlt else palette.surface
        Toggle.SHIFT -> if (shiftActive) palette.surfaceAlt else palette.surface
        null -> palette.surface
    }

    private fun idleText(key: Key): Int = when (key.toggle) {
        Toggle.CTRL -> if (ctrlActive) palette.accent else palette.text
        Toggle.ALT -> if (altActive) palette.accent else palette.text
        Toggle.SHIFT -> if (shiftActive) palette.accent else palette.text
        null -> palette.text
    }

    private fun toggle(which: Toggle) {
        when (which) {
            Toggle.CTRL -> {
                ctrlActive = !ctrlActive
                styleToggle(ctrlKey, ctrlActive)
                listener?.onCtrlStateChanged(ctrlActive)
            }
            Toggle.ALT -> {
                altActive = !altActive
                styleToggle(altKey, altActive)
                listener?.onAltStateChanged(altActive)
            }
            Toggle.SHIFT -> {
                shiftActive = !shiftActive
                styleToggle(shiftKey, shiftActive)
                listener?.onShiftStateChanged(shiftActive)
            }
        }
    }

    private fun styleToggle(view: TextView, active: Boolean) {
        view.background = keyBackground(
            if (active) palette.surfaceAlt else palette.surface,
            palette.border,
            if (active) palette.accent else palette.text
        )
        view.setTextColor(if (active) palette.accent else palette.text)
    }

    fun readCtrl(): Boolean = ctrlActive

    fun readAlt(): Boolean = altActive

    fun readShift(): Boolean = shiftActive

    fun reset() {
        ctrlActive = false
        altActive = false
        shiftActive = false
        if (::ctrlKey.isInitialized) styleToggle(ctrlKey, false)
        if (::altKey.isInitialized) styleToggle(altKey, false)
        if (::shiftKey.isInitialized) styleToggle(shiftKey, false)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = dp(KEY_HEIGHT_DP) * 2 + dp(GAP_DP) * 4
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
    }
}
