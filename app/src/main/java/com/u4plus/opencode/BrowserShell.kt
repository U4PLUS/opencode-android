package com.u4plus.opencode

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import org.json.JSONTokener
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
    initialPalette: Palette,
    private val onPaletteChanged: (Palette) -> Unit,
    private val onRemote: () -> Unit,
    private val onUpdate: () -> Unit,
    private val onTerminal: () -> Unit,
    private val onSettings: () -> Unit,
    private val onDownload: (String, String?, String?, String?, Long) -> Unit
) {
    var palette: Palette = initialPalette
        private set

    val view: View

    private val root: LinearLayout
    private val bar: LinearLayout
    private val tabStrip: LinearLayout
    private val content: FrameLayout
    private val divider: View
    private val plusButton: MaterialButton
    private val moreButton: MaterialButton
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

    private fun iconButton(label: String, onClick: (View) -> Unit): MaterialButton =
        MaterialButton(activity).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            textSize = if (label == "⋯") 22f else 24f
            setCornerRadius(activity.dp(20))
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            setPadding(activity.dp(8), 0, activity.dp(8), 0)
            stateListAnimator = null
            elevation = 0f
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            rippleColor = ColorStateList.valueOf(withAlpha(palette.text, 28))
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
        val field = activity.materialField(palette, "https://example.com", uri = true).apply {
            edit.textSize = 14f
        }
        val wrap = FrameLayout(activity).apply {
            setPadding(activity.dp(24), activity.dp(12), activity.dp(24), 0)
            addView(field.layout, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("输入网址")
            .setView(wrap)
            .setPositiveButton("打开") { _, _ -> openUrl(field.text()) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDownloadDialog() {
        val field = activity.materialField(palette, "https://example.com/file.zip", uri = true).apply {
            edit.textSize = 14f
        }
        val wrap = FrameLayout(activity).apply {
            setPadding(activity.dp(24), activity.dp(12), activity.dp(24), 0)
            addView(field.layout, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("下载链接")
            .setMessage("输入文件直链，将保存到 /sdcard/Download/")
            .setView(wrap)
            .setPositiveButton("下载") { _, _ ->
                val text = field.text().trim()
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
        val input = activity.materialField(palette, "输入网址或搜索", uri = true).apply {
            edit.textSize = 14f
            edit.imeOptions = EditorInfo.IME_ACTION_GO
            edit.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    openUrl(text())
                    true
                } else {
                    false
                }
            }
        }
        inputRow.addView(input.layout, LinearLayout.LayoutParams(0, WRAP, 1f))
        val go = activity.materialButton("打开", palette, ButtonStyle.FILLED) {
            openUrl(input.text())
        }
        inputRow.addView(go, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = activity.dp(8) })
        box.addView(inputRow, LinearLayout.LayoutParams(MATCH, WRAP))

        box.addView(
            activity.sectionTitle("快捷方式", palette),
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
        box.addView(
            activity.label("提示：标签最多 4 个；OpenCode 标签固定保留。", 12f, palette.muted).apply {
                setPadding(0, activity.dp(20), 0, 0)
            }
        )
        scroll.addView(box, ViewGroup.LayoutParams(MATCH, WRAP))
        return scroll
    }

    private fun shortcut(
        mark: String,
        title: String,
        subtitle: String,
        markColor: Int,
        onClick: () -> Unit
    ): View {
        val card = activity.materialCard(palette, radius = 20, padding = 14).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
        card.addView(row, FrameLayout.LayoutParams(MATCH, WRAP))
        return card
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
        val script = """
            (function(){try{
              var root=document.documentElement;
              var body=document.body||root;
              var cs=getComputedStyle(root);
              var probe=document.getElementById('__oc_theme_probe');
              if(!probe){
                probe=document.createElement('span');
                probe.id='__oc_theme_probe';
                probe.style.cssText='position:fixed;left:-9999px;top:-9999px;visibility:hidden;pointer-events:none';
                body.appendChild(probe);
              }
              function raw(name){var v=cs.getPropertyValue(name);return v?String(v).trim():'';}
              function norm(v){
                if(!v)return '';
                if(!window.CSS||!CSS.supports||!CSS.supports('color',v))return '';
                probe.style.color='';
                probe.style.color=v;
                var c=getComputedStyle(probe).color;
                return c&&c!=='rgba(0, 0, 0, 0)'?c:'';
              }
              function pick(names,fallback){
                for(var i=0;i<names.length;i++){var n=norm(raw(names[i]));if(n)return n;}
                return fallback||'';
              }
              function styleColor(el,prop){
                var c=getComputedStyle(el)[prop];
                return norm(c);
              }
              var bodyBg=styleColor(body,'backgroundColor');
              if(!bodyBg||bodyBg==='rgba(0, 0, 0, 0)')bodyBg=styleColor(root,'backgroundColor');
              var bg=pick(['--background-base','--v2-background-bg-base','--oc-bg'],bodyBg);
              var text=pick(['--text-strong','--text-base','--v2-text-text-base','--oc-text-strong'],styleColor(body,'color'));
              var surface=pick(['--background-stronger','--background-strong','--surface-raised-stronger','--surface-raised-strong','--surface-float-base','--v2-background-bg-layer-01','--oc-card'],'');
              var surfaceAlt=pick(['--surface-raised-base','--background-weak','--surface-weak','--surface-inset-base','--v2-background-bg-layer-02','--oc-card'],'');
              var border=pick(['--border-weak-base','--border-base','--v2-border-border-base','--oc-border-weak'],'');
              var muted=pick(['--text-base','--text-weak','--v2-text-text-muted','--oc-text-base'],'');
              var accent=pick(['--v2-text-text-accent','--text-interactive-base','--border-selected','--icon-interactive-base','--v2-background-bg-accent','--button-primary-base'],'');
              var danger=pick(['--text-critical-base','--border-critical-base','--v2-state-fg-danger','--oc-error'],'');
              var scheme=((cs.colorScheme||'')+' '+(getComputedStyle(body).colorScheme||'')).toLowerCase();
              if(scheme.indexOf('dark')>=0)scheme='dark';
              else if(scheme.indexOf('light')>=0)scheme='light';
              else scheme='';
              return JSON.stringify({bg:bg,surface:surface,surfaceAlt:surfaceAlt,border:border,text:text,muted:muted,accent:accent,danger:danger,scheme:scheme});
            }catch(e){return '';}})()
        """.trimIndent()
        view.evaluateJavascript(script) { raw ->
            val jsonText = try {
                (JSONTokener(raw).nextValue() as? String) ?: raw
            } catch (e: Exception) {
                raw
            }
            if (jsonText.isBlank()) return@evaluateJavascript
            val obj = try {
                JSONObject(jsonText)
            } catch (e: Exception) {
                return@evaluateJavascript
            }
            val bg = parseCssColor(obj.optString("bg")) ?: return@evaluateJavascript
            val scheme = obj.optString("scheme").lowercase(Locale.ROOT)
            val dark = when {
                scheme.contains("dark") -> true
                scheme.contains("light") -> false
                else -> colorLuminance(bg) < 0.5
            }
            val next = Palette.fromTheme(
                dark = dark,
                bg = bg,
                surface = parseCssColor(obj.optString("surface")),
                surfaceAlt = parseCssColor(obj.optString("surfaceAlt")),
                border = parseCssColor(obj.optString("border")),
                text = parseCssColor(obj.optString("text")),
                muted = parseCssColor(obj.optString("muted")),
                accent = parseCssColor(obj.optString("accent")),
                danger = parseCssColor(obj.optString("danger"))
            )
            if (next != palette) {
                palette = next
                ThemeStore.save(activity, next)
                applyPalette()
            }
        }
    }

    private fun parseCssColor(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val text = raw.trim().trim('"')
        if (text.startsWith("#")) {
            val hex = text.substring(1)
            return when (hex.length) {
                3 -> {
                    val r = hex[0].toString().repeat(2).toIntOrNull(16) ?: return null
                    val g = hex[1].toString().repeat(2).toIntOrNull(16) ?: return null
                    val b = hex[2].toString().repeat(2).toIntOrNull(16) ?: return null
                    Color.rgb(r, g, b)
                }
                4 -> {
                    val r = hex[0].toString().repeat(2).toIntOrNull(16) ?: return null
                    val g = hex[1].toString().repeat(2).toIntOrNull(16) ?: return null
                    val b = hex[2].toString().repeat(2).toIntOrNull(16) ?: return null
                    Color.rgb(r, g, b)
                }
                6, 8 -> {
                    val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
                    val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
                    val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
                    Color.rgb(r, g, b)
                }
                else -> null
            }
        }
        val match = Regex("""rgba?\(\s*([0-9.]+%?)\s*[,\s]\s*([0-9.]+%?)\s*[,\s]\s*([0-9.]+%?)""").find(text)
            ?: return null
        fun channel(value: String): Int {
            return if (value.endsWith("%")) {
                ((value.dropLast(1).toFloatOrNull() ?: 0f) * 2.55f).toInt().coerceIn(0, 255)
            } else {
                (value.toFloatOrNull() ?: 0f).toInt().coerceIn(0, 255)
            }
        }
        return Color.rgb(match.groupValues[1].let(::channel), match.groupValues[2].let(::channel), match.groupValues[3].let(::channel))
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
        handler.postDelayed(themePoll, 2000)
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
            handler.postDelayed(this, 2000)
        }
    }

    private companion object {
        const val MAX_TABS = 4
        val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
