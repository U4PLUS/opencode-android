package com.u4plus.opencode

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.HttpAuthHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * The browser-like shell shown after OpenCode is ready.
 *
 * The local OpenCode page is a pinned tab so an external login page can never
 * replace it. Up to [MAX_TABS] tabs are kept alive as separate WebViews; when
 * the limit is reached the least recently used non-pinned tab is closed.
 */
class BrowserShell(
    private val activity: Activity,
    private var password: String,
    initialDark: Boolean,
    private val onPaletteChanged: (Palette) -> Unit,
    private val onRemote: () -> Unit,
    private val onUpdate: () -> Unit,
    private val onTerminal: () -> Unit,
    private val onSettings: () -> Unit,
    private val onDownload: (String, String?, String?, String?, Long) -> Unit
) {
    var palette: Palette = Palette(initialDark)
        private set

    val view: View

    private val root: LinearLayout
    private val bar: LinearLayout
    private val tabStrip: LinearLayout
    private val content: FrameLayout
    private val divider: View
    private val plusButton: TextView
    private val moreButton: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val tabs = mutableListOf<Tab>()
    private var activeId = -1
    private var nextId = 1

    private data class Tab(
        val id: Int,
        var title: String,
        var url: String,
        var webView: WebView?,
        var pinned: Boolean = false,
        var home: Boolean = false,
        var lastUsed: Long = 0L
    )

    init {
        root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }
        bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(4), 0, activity.dp(4), 0)
            setBackgroundColor(palette.surface)
        }
        tabStrip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(4), 0, activity.dp(4), 0)
        }
        plusButton = iconButton("+") { openHome() }
        moreButton = iconButton("⋯") { anchor -> showMenu(anchor) }
        bar.addView(plusButton, LinearLayout.LayoutParams(activity.dp(40), activity.dp(40)))
        val scroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(
                tabStrip,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
        bar.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        bar.addView(moreButton, LinearLayout.LayoutParams(activity.dp(40), activity.dp(40)))
        divider = View(activity).apply { setBackgroundColor(palette.border) }
        content = FrameLayout(activity).apply { setBackgroundColor(palette.bg) }
        root.addView(
            bar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(48))
        )
        root.addView(
            divider,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(1))
        )
        root.addView(
            content,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        view = root
        openLocalTab()
    }

    // ------------------------------------------------------------------ tabs

    private fun openLocalTab() {
        val existing = tabs.firstOrNull { it.pinned }
        if (existing != null) {
            selectTab(existing.id)
            return
        }
        val id = nextId++
        val web = newWebView(id)
        val tab = Tab(id, "OpenCode", localUrl(), web, pinned = true)
        tabs.add(tab)
        web.loadUrl(tab.url)
        selectTab(id)
    }

    private fun openHome() {
        val home = tabs.firstOrNull { it.home }
        if (home != null) {
            selectTab(home.id)
            return
        }
        val tab = Tab(nextId++, "主页", "", null, home = true)
        tabs.add(tab)
        selectTab(tab.id)
    }

    private fun openUrl(raw: String, newTab: Boolean = true) {
        val url = normalize(raw)
        if (url.isEmpty()) return
        if (!newTab) {
            val tab = activeTab()
            val web = tab?.webView
            if (tab != null && !tab.home && web != null) {
                tab.url = url
                web.loadUrl(url)
                return
            }
        }
        if (tabs.size >= MAX_TABS) closeLeastRecentlyUsed()
        val id = nextId++
        val web = newWebView(id)
        val tab = Tab(id, hostTitle(url), url, web)
        tabs.add(tab)
        web.loadUrl(url)
        selectTab(id)
    }

    private fun selectTab(id: Int) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        activeId = id
        tab.lastUsed = System.currentTimeMillis()
        content.removeAllViews()
        if (tab.home) {
            content.addView(buildHomeView(), FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            val web = tab.webView
            if (web != null) {
                (web.parent as? ViewGroup)?.removeView(web)
                content.addView(web, FrameLayout.LayoutParams(MATCH, MATCH))
                web.setBackgroundColor(palette.bg)
            }
        }
        rebuildTabs()
        if (tab.pinned) {
            tab.webView?.postDelayed({ syncTheme(tab.webView) }, 350)
        }
    }

    private fun closeTab(id: Int) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        if (tab.pinned) return
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        tab.webView?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        if (activeId == id) {
            val next = tabs.getOrNull(index.coerceAtMost(tabs.size - 1)) ?: tabs.firstOrNull()
            if (next != null) selectTab(next.id) else openHome()
        } else {
            rebuildTabs()
        }
    }

    private fun closeLeastRecentlyUsed() {
        val candidate = tabs.filter { !it.pinned && !it.home }.minByOrNull { it.lastUsed }
        if (candidate != null) closeTab(candidate.id)
    }

    private fun activeTab(): Tab? = tabs.firstOrNull { it.id == activeId }

    private fun findTab(id: Int): Tab? = tabs.firstOrNull { it.id == id }

    // --------------------------------------------------------------- top bar

    private fun iconButton(label: String, onClick: (View) -> Unit): TextView =
        TextView(activity).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            textSize = if (label == "⋯") 22f else 24f
            background = ripple(Color.TRANSPARENT, activity.dp(20), withAlpha(palette.text, 28))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick(this) }
        }

    private fun rebuildTabs() {
        tabStrip.removeAllViews()
        tabs.forEach { tab ->
            val active = tab.id == activeId
            val chip = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.dp(10), 0, activity.dp(4), 0)
                background = ripple(
                    if (active) palette.surfaceAlt else Color.TRANSPARENT,
                    activity.dp(14),
                    withAlpha(palette.text, 24),
                    if (active) palette.border else null,
                    if (active) activity.dp(1) else 0
                )
                setOnClickListener { selectTab(tab.id) }
            }
            val title = TextView(activity).apply {
                text = tab.title.ifBlank { if (tab.home) "主页" else "新标签" }
                setTextColor(if (active) palette.text else palette.muted)
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = activity.dp(150)
                setPadding(activity.dp(4), activity.dp(6), activity.dp(4), activity.dp(6))
                setOnClickListener { selectTab(tab.id) }
            }
            chip.addView(title, LinearLayout.LayoutParams(WRAP, WRAP))
            if (!tab.pinned) {
                val close = TextView(activity).apply {
                    text = "×"
                    setTextColor(palette.muted)
                    textSize = 16f
                    gravity = Gravity.CENTER
                    setPadding(activity.dp(6), 0, activity.dp(6), 0)
                    setOnClickListener { closeTab(tab.id) }
                }
                chip.addView(close, LinearLayout.LayoutParams(activity.dp(28), MATCH))
            }
            tabStrip.addView(
                chip,
                LinearLayout.LayoutParams(WRAP, activity.dp(34)).apply { marginEnd = activity.dp(6) }
            )
        }
    }

    private fun showMenu(anchor: View) {
        val popup = PopupWindow(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(6), activity.dp(6), activity.dp(6), activity.dp(6))
            background = rounded(palette.surface, activity.dp(16), palette.border, activity.dp(1))
        }
        fun item(label: String, enabled: Boolean = true, action: () -> Unit) {
            val tv = TextView(activity).apply {
                text = label
                setTextColor(if (enabled) palette.text else palette.muted)
                textSize = 14f
                setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
                isEnabled = enabled
                background = ripple(Color.TRANSPARENT, activity.dp(10), withAlpha(palette.text, 24))
                setOnClickListener {
                    popup.dismiss()
                    action()
                }
            }
            box.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val web = activeTab()?.webView
        item("后退", web?.canGoBack() == true) { web?.goBack() }
        item("前进", web?.canGoForward() == true) { web?.goForward() }
        item("刷新") { web?.reload() }
        item("主页") { openHome() }
        item("输入网址") { showUrlDialog() }
        item("下载链接") { showDownloadDialog() }
        item("在系统浏览器打开") {
            val tab = activeTab()
            val current = tab?.webView?.url ?: tab?.url
            val url = when {
                tab == null -> null
                // On the local OpenCode page always hand over the auto-login URL,
                // not whatever internal route the SPA currently shows.
                tab.pinned || isLocal(current) -> localUrl()
                else -> current
            }
            if (!url.isNullOrBlank()) openExternal(url)
        }
        box.addView(
            View(activity).apply { setBackgroundColor(palette.border) },
            LinearLayout.LayoutParams(MATCH, activity.dp(1)).apply {
                topMargin = activity.dp(4)
                bottomMargin = activity.dp(4)
            }
        )
        item("检查更新") { onUpdate() }
        item("远程访问") { onRemote() }
        item("设置") { onSettings() }
        item("终端") { onTerminal() }
        popup.contentView = box
        popup.width = activity.dp(220)
        popup.height = WRAP
        popup.isFocusable = true
        popup.isOutsideTouchable = true
        popup.elevation = activity.dp(8).toFloat()
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.showAsDropDown(anchor, anchor.width - activity.dp(220), activity.dp(4))
    }

    private fun showUrlDialog() {
        val input = EditText(activity).apply {
            hint = "https://example.com"
            setHintTextColor(palette.muted)
            setTextColor(palette.text)
            textSize = 14f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
            background = rounded(palette.surfaceAlt, activity.dp(12), palette.border, activity.dp(1))
        }
        val wrap = FrameLayout(activity).apply {
            setPadding(activity.dp(20), activity.dp(8), activity.dp(20), 0)
            addView(input, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        AlertDialog.Builder(activity)
            .setTitle("输入网址")
            .setView(wrap)
            .setPositiveButton("打开") { _, _ -> openUrl(input.text.toString()) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDownloadDialog() {
        val input = EditText(activity).apply {
            hint = "https://example.com/file.zip"
            setHintTextColor(palette.muted)
            setTextColor(palette.text)
            textSize = 14f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
            background = rounded(palette.surfaceAlt, activity.dp(12), palette.border, activity.dp(1))
        }
        val wrap = FrameLayout(activity).apply {
            setPadding(activity.dp(20), activity.dp(8), activity.dp(20), 0)
            addView(input, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        AlertDialog.Builder(activity)
            .setTitle("下载链接")
            .setMessage("输入文件直链，将保存到 /sdcard/Download/")
            .setView(wrap)
            .setPositiveButton("下载") { _, _ ->
                val text = input.text.toString().trim()
                val target = if (text.contains("://")) text else if (text.isNotBlank()) "https://$text" else ""
                if (!target.startsWith("http://", true) && !target.startsWith("https://", true)) {
                    Toast.makeText(activity, "请输入 http/https 下载链接", Toast.LENGTH_SHORT).show()
                } else {
                    onDownload(target, null, null, null, -1L)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------------------------------------------------------- content

    private fun buildHomeView(): View {
        val scroll = ScrollView(activity).apply { setBackgroundColor(palette.bg) }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(24), activity.dp(20), activity.dp(24))
        }
        box.addView(activity.label("主页", 26f, palette.text, true))
        box.addView(activity.label("OpenCode 客户端 · 极简浏览器", 13f, palette.muted).apply {
            setPadding(0, activity.dp(6), 0, activity.dp(20))
        })

        val inputRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val input = EditText(activity).apply {
            hint = "输入网址或搜索"
            setHintTextColor(palette.muted)
            setTextColor(palette.text)
            textSize = 14f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            background = rounded(palette.surfaceAlt, activity.dp(14), palette.border, activity.dp(1))
            setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    openUrl(text.toString())
                    true
                } else {
                    false
                }
            }
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f))
        val go = TextView(activity).apply {
            text = "打开"
            gravity = Gravity.CENTER
            setTextColor(palette.onAccent)
            textSize = 14f
            background = ripple(palette.accent, activity.dp(14), withAlpha(palette.onAccent, 40))
            setPadding(activity.dp(16), activity.dp(10), activity.dp(16), activity.dp(10))
            setOnClickListener { openUrl(input.text.toString()) }
        }
        inputRow.addView(go, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = activity.dp(8) })
        box.addView(inputRow, LinearLayout.LayoutParams(MATCH, WRAP))

        box.addView(
            sectionLabel("快捷方式"),
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = activity.dp(24) }
        )
        box.addView(
            shortcut("O", "OpenCode", "本地服务 · 127.0.0.1:4096", palette.accent) { openLocalTab() },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = activity.dp(10) }
        )
        box.addView(
            shortcut("o", "opencode.ai", "控制台与工作区", palette.text) {
                openUrl("https://opencode.ai/console/workspace")
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = activity.dp(10) }
        )
        box.addView(
            shortcut("G", "GitHub", "github.com", palette.text) {
                openUrl("https://github.com/")
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = activity.dp(10) }
        )
        box.addView(activity.label("提示：标签最多 4 个；OpenCode 标签固定保留。", 12f, palette.muted).apply {
            setPadding(0, activity.dp(20), 0, 0)
        })
        scroll.addView(box, ViewGroup.LayoutParams(MATCH, WRAP))
        return scroll
    }

    private fun sectionLabel(text: String): TextView =
        activity.label(text, 12f, palette.muted, true).apply { letterSpacing = 0.08f }

    private fun shortcut(
        mark: String,
        title: String,
        subtitle: String,
        markColor: Int,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
            background = ripple(
                palette.surface,
                activity.dp(16),
                withAlpha(palette.text, 20),
                palette.border,
                activity.dp(1)
            )
            setOnClickListener { onClick() }
        }
        val badge = TextView(activity).apply {
            text = mark
            gravity = Gravity.CENTER
            setTextColor(markColor)
            textSize = 18f
            background = rounded(withAlpha(markColor, 24), activity.dp(12))
        }
        row.addView(badge, LinearLayout.LayoutParams(activity.dp(40), activity.dp(40)))
        val text = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(12), 0, 0, 0)
        }
        text.addView(activity.label(title, 15f, palette.text, true))
        text.addView(activity.label(subtitle, 12f, palette.muted).apply {
            setPadding(0, activity.dp(3), 0, 0)
        })
        row.addView(text, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(activity.label("›", 22f, palette.muted))
        return row
    }

    // ---------------------------------------------------------------- webview

    private fun newWebView(tabId: Int): WebView {
        val web = WebView(activity)
        web.setBackgroundColor(palette.bg)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                val tab = findTab(tabId) ?: return
                tab.url = url ?: tab.url
                if (tab.title.isBlank() || tab.title == "新标签") tab.title = hostTitle(tab.url)
                if (tabId == activeId) rebuildTabs()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val tab = findTab(tabId) ?: return
                tab.url = url ?: tab.url
                if (tab.title.isBlank() || tab.title == "新标签") tab.title = hostTitle(tab.url)
                if (tabId == activeId) rebuildTabs()
                if (tab.pinned) syncTheme(view)
            }

            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: HttpAuthHandler?,
                host: String?,
                realm: String?
            ) {
                if (isLocal(view?.url)) handler?.proceed("opencode", password) else handler?.cancel()
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return handleSpecialUrl(url)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                val tab = findTab(tabId) ?: return
                tab.url = url ?: tab.url
                if (tabId == activeId) rebuildTabs()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                val tab = findTab(tabId) ?: return
                if (!title.isNullOrBlank()) tab.title = title
                if (tabId == activeId) rebuildTabs()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val msg = resultMsg ?: return false
                val transport = msg.obj as? WebView.WebViewTransport ?: return false
                if (tabs.size >= MAX_TABS) closeLeastRecentlyUsed()
                val newId = nextId++
                val newWeb = newWebView(newId)
                val tab = Tab(newId, "新标签", "", newWeb)
                tabs.add(tab)
                transport.webView = newWeb
                msg.sendToTarget()
                selectTab(newId)
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                val tab = tabs.firstOrNull { it.webView === window } ?: return
                closeTab(tab.id)
            }
        }
        web.setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
            if (!url.isNullOrBlank()) {
                onDownload(url, userAgent, contentDisposition, mimetype, contentLength)
            }
        }
        return web
    }

    private fun handleSpecialUrl(url: String): Boolean {
        val scheme = Uri.parse(url).scheme?.lowercase(Locale.ROOT) ?: return false
        return when (scheme) {
            "http", "https" -> false
            else -> {
                openExternal(url)
                true
            }
        }
    }

    private fun openExternal(url: String) {
        if (url.isBlank()) return
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(activity, "无法打开链接", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isLocal(url: String?): Boolean {
        val host = Uri.parse(url ?: "").host ?: return false
        return host == "127.0.0.1" || host == "localhost"
    }

    private fun localUrl(): String =
        if (password.isEmpty()) "http://127.0.0.1:4096/"
        else "http://127.0.0.1:4096/?password=" + Uri.encode(password)

    private fun normalize(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        if (text.contains("://")) return text
        if (text.startsWith("localhost", true) || text.startsWith("127.")) return "http://$text"
        if (text.contains('.') && !text.contains(' ')) return "https://$text"
        return "https://www.bing.com/search?q=" + Uri.encode(text)
    }

    private fun hostTitle(url: String): String {
        val host = Uri.parse(url).host ?: return url
        return host.removePrefix("www.")
    }

    /** Updates the password used by the local tab's URL token and auth handler. */
    fun updatePassword(newPassword: String) {
        password = newPassword
        reloadLocal()
    }

    /** Reloads the pinned local OpenCode tab so it picks up the new token. */
    fun reloadLocal() {
        val tab = tabs.firstOrNull { it.pinned }
        if (tab == null) {
            openLocalTab()
            return
        }
        tab.url = localUrl()
        tab.webView?.loadUrl(tab.url)
        selectTab(tab.id)
    }

    // ------------------------------------------------------------------ theme

    private fun syncTheme(view: WebView?) {
        view ?: return
        view.evaluateJavascript(
            "(function(){try{var e=document.body||document.documentElement;" +
                "var c=getComputedStyle(e).backgroundColor;" +
                "if(!c||c==='rgba(0, 0, 0, 0)')c=getComputedStyle(document.documentElement).backgroundColor;" +
                "return c||'';}catch(e){return '';}})()"
        ) { raw ->
            val color = parseCssColor(raw) ?: return@evaluateJavascript
            val dark = luminance(color) < 0.5
            if (dark != palette.dark) {
                palette = Palette(dark)
                ThemeStore.save(activity, dark)
                applyPalette()
            }
        }
    }

    private fun parseCssColor(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val text = raw.trim().trim('"')
        val match = Regex("""rgba?\(\s*(\d+)[,\s]+(\d+)[,\s]+(\d+)""").find(text) ?: return null
        val r = match.groupValues[1].toIntOrNull() ?: return null
        val g = match.groupValues[2].toIntOrNull() ?: return null
        val b = match.groupValues[3].toIntOrNull() ?: return null
        return Color.rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    }

    private fun luminance(color: Int): Double {
        val r = Color.red(color) / 255.0
        val g = Color.green(color) / 255.0
        val b = Color.blue(color) / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun applyPalette() {
        root.setBackgroundColor(palette.bg)
        bar.setBackgroundColor(palette.surface)
        divider.setBackgroundColor(palette.border)
        content.setBackgroundColor(palette.bg)
        plusButton.setTextColor(palette.text)
        moreButton.setTextColor(palette.text)
        rebuildTabs()
        val tab = activeTab()
        if (tab?.home == true) {
            content.removeAllViews()
            content.addView(buildHomeView(), FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            tab?.webView?.setBackgroundColor(palette.bg)
        }
        onPaletteChanged(palette)
    }

    // --------------------------------------------------------------- lifecycle

    fun onResume() {
        handler.removeCallbacks(themePoll)
        handler.postDelayed(themePoll, 2500)
    }

    fun onPause() {
        handler.removeCallbacks(themePoll)
    }

    fun destroy() {
        handler.removeCallbacks(themePoll)
        tabs.forEach { tab ->
            tab.webView?.let { web ->
                (web.parent as? ViewGroup)?.removeView(web)
                web.destroy()
            }
        }
        tabs.clear()
        content.removeAllViews()
    }

    /** Returns true when the back key was consumed by the browser. */
    fun onBack(): Boolean {
        val tab = activeTab() ?: return false
        if (tab.home) {
            val target = tabs.firstOrNull { it.pinned } ?: tabs.firstOrNull { !it.home }
            if (target != null) {
                selectTab(target.id)
                return true
            }
            return false
        }
        val web = tab.webView
        if (web != null && web.canGoBack()) {
            web.goBack()
            return true
        }
        val local = tabs.firstOrNull { it.pinned }
        if (local != null && local.id != tab.id) {
            selectTab(local.id)
            return true
        }
        if (tabs.size > 1) {
            val target = tabs.firstOrNull { it.id != tab.id }
            if (target != null) {
                selectTab(target.id)
                return true
            }
        }
        return false
    }

    private val themePoll = object : Runnable {
        override fun run() {
            val tab = tabs.firstOrNull { it.pinned }
            if (tab != null && tab.id == activeId) syncTheme(tab.webView)
            handler.postDelayed(this, 2500)
        }
    }

    private companion object {
        const val MAX_TABS = 4
        val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
