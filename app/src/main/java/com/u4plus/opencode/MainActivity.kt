package com.u4plus.opencode

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.HttpAuthHandler
import android.webkit.MimeTypeMap
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.io.File
import java.net.NetworkInterface
import java.util.Locale

class MainActivity : Activity(), TerminalViewClient, TerminalSessionClient, ExtraKeysBar.Listener {
    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private var screen: View? = null
    private var webView: WebView? = null
    private var browser: BrowserShell? = null
    private var terminalView: TerminalView? = null
    private var session: TerminalSession? = null
    private lateinit var extraKeys: ExtraKeysBar
    private var statusLabel: TextView? = null
    private var password: String = ""
    private var generating = false
    private var checkingUpdate = false
    private var pendingUpdateApk: String? = null
    private var pendingStorageAction: (() -> Unit)? = null
    private var storageRequestInFlight = false

    /** Native interaction layers, from top (foreground) to bottom. */
    private enum class Layer { SETUP, STARTING, PERMISSION, BROWSER, SETTINGS, TERMINAL }
    private var layer = Layer.SETUP
    private var imeVisible = false
    private val visibleFrame = Rect()

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = ThemeStore.palette(this)
        root = FrameLayout(this).apply { setBackgroundColor(palette.bg) }
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }
        content = FrameLayout(this).apply { setBackgroundColor(palette.bg) }
        extraKeys = ExtraKeysBar(this, palette).apply {
            visibility = View.GONE
            listener = this@MainActivity
        }
        outer.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        outer.addView(
            extraKeys,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(
            outer,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { handleBackPressed() }
        }
        applyBars(palette)
        // Track IME visibility so a tap can reopen the keyboard without toggling it away.
        root.viewTreeObserver.addOnGlobalLayoutListener {
            root.getWindowVisibleDisplayFrame(visibleFrame)
            val screenHeight = resources.displayMetrics.heightPixels
            imeVisible = screenHeight - visibleFrame.bottom > screenHeight * 0.15
        }
        password = Installer.password(this) ?: ""
        requestStoragePermission { Installer.ensureWorkDir(this) }
        if (password.isEmpty()) showSetup() else beginProvisioning()
    }

    private fun hasStoragePermission(): Boolean =
        checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /**
     * Runs [action] once storage is ready. If either storage permission is
     * missing it is requested automatically and the action runs after grant.
     */
    private fun requestStoragePermission(action: (() -> Unit)? = null): Boolean {
        if (hasStoragePermission()) {
            action?.invoke()
            return true
        }
        if (action != null) pendingStorageAction = action
        if (!storageRequestInFlight) {
            storageRequestInFlight = true
            requestPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                REQUEST_STORAGE
            )
        }
        return false
    }

    private fun setScreen(view: View, keysVisible: Boolean) {
        content.removeAllViews()
        content.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        if (keysVisible) {
            extraKeys.visibility = View.VISIBLE
        } else {
            extraKeys.visibility = View.GONE
            extraKeys.reset()
        }
        screen = view
    }

    // ---------------------------------------------------------------- setup screen

    private fun showSetup() {
        layer = Layer.SETUP
        browser?.destroy()
        browser = null
        webView = null
        terminalView = null
        statusLabel = null
        val palette = ThemeStore.palette(this)
        applyBars(palette)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.bg)
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(32), dp(20), dp(32))
        }
        val card = materialCard(palette, radius = 28, padding = 24)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(brandBadge("O", palette, 60), LinearLayout.LayoutParams(dp(60), dp(60)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        col.addView(TextView(this).apply {
            text = "OpenCode"
            setTextColor(palette.text)
            textSize = 26f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        })
        col.addView(TextView(this).apply {
            text = "Android 客户端"
            setTextColor(palette.muted)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, dp(20))
        })
        col.addView(TextView(this).apply {
            text = "首次使用请设置 OpenCode 服务密码。\n远程访问账号固定为 opencode。"
            setTextColor(palette.text)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, dp(20))
        })
        val p1 = materialField(palette, "设定密码（至少 4 位）", password = true)
        val p2 = materialField(palette, "再次输入确认", password = true)
        col.addView(p1.layout, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(p2.layout, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })

        col.addView(
            materialButton("设置密码并启动", palette) {
                val a = p1.text()
                val b = p2.text()
                if (a != a.trim()) {
                    Toast.makeText(this@MainActivity, "密码首尾不能有空格", Toast.LENGTH_SHORT).show(); return@materialButton
                }
                if (a.length < 4) {
                    Toast.makeText(this@MainActivity, "密码至少 4 位", Toast.LENGTH_SHORT).show(); return@materialButton
                }
                if (a != b) {
                    Toast.makeText(this@MainActivity, "两次输入不一致", Toast.LENGTH_SHORT).show(); return@materialButton
                }
                val finishSetup = {
                    Installer.setPassword(this@MainActivity, a)
                    password = a
                    beginProvisioning()
                }
                if (Installer.workDirChosen(this@MainActivity)) {
                    finishSetup()
                } else {
                    chooseWorkspace { ok -> if (ok) finishSetup() }
                }
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(20) }
        )
        col.addView(TextView(this).apply {
            text = "密码只保存在本机，可在设置中修改。\n工作区位置可在首次启动时选择，之后也能在设置中更改。"
            setTextColor(palette.muted)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        })
        card.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        center.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
        scroll.addView(center, ViewGroup.LayoutParams(MATCH, MATCH))
        setScreen(scroll, false)
    }

    // ------------------------------------------------------- workspace / storage

    /** First-run (or manual) choice between the default workspace and a custom /sdcard folder. */
    private fun chooseWorkspace(onDone: (Boolean) -> Unit) {
        val defaultPath = Installer.displayPath(Installer.defaultWorkDir())
        val current = Installer.displayWorkDir(this)
        MaterialAlertDialogBuilder(this)
            .setTitle("选择工作区位置")
            .setMessage(
                "项目文件保存在哪里？\n\n" +
                    "默认：$defaultPath\n当前：$current\n\n" +
                    "工作区会显示在 OpenCode 中，之后可在「设置」里更改。"
            )
            .setPositiveButton("使用默认位置") { _, _ ->
                requestStoragePermission {
                    val ok = Installer.useDefaultWorkDir(this)
                    if (!ok) {
                        Toast.makeText(this, "无法创建默认工作区 $defaultPath", Toast.LENGTH_LONG).show()
                    }
                    onDone(ok)
                }
            }
            .setNeutralButton("自定义位置") { _, _ -> showWorkspaceInputDialog(onDone) }
            .setNegativeButton("取消") { _, _ -> onDone(false) }
            .setOnCancelListener { onDone(false) }
            .show()
    }

    private fun showWorkspaceInputDialog(onDone: (Boolean) -> Unit) {
        val palette = ThemeStore.palette(this)
        val field = materialField(
            palette,
            "工作区路径",
            initial = Installer.displayWorkDir(this@MainActivity),
            uri = true
        )
        val wrap = FrameLayout(this).apply {
            setPadding(dp(24), dp(12), dp(24), 0)
            addView(field.layout, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("自定义工作区位置")
            .setMessage("请输入 /sdcard 下的文件夹路径，例如 /sdcard/opencode 或 /sdcard/projects/work。目录不存在会自动创建。")
            .setView(wrap)
            .setPositiveButton("确定") { _, _ ->
                val raw = field.text()
                requestStoragePermission {
                    val ok = try {
                        val dir = Installer.setWorkDir(this, raw)
                        Toast.makeText(this, "工作区已设为 ${Installer.displayPath(dir)}", Toast.LENGTH_SHORT).show()
                        true
                    } catch (e: Exception) {
                        Toast.makeText(this, e.message ?: "无效的工作区路径", Toast.LENGTH_LONG).show()
                        false
                    }
                    if (ok) {
                        onDone(true)
                    } else {
                        ui.post { showWorkspaceInputDialog(onDone) }
                    }
                }
            }
            .setNegativeButton("取消") { _, _ -> onDone(false) }
            .setOnCancelListener { onDone(false) }
            .show()
    }

    private fun showPermissionScreen() {
        browser?.destroy()
        browser = null
        webView = null
        terminalView = null
        layer = Layer.PERMISSION
        val palette = ThemeStore.palette(this)
        applyBars(palette)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.bg)
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(32), dp(20), dp(32))
        }
        val card = materialCard(palette, radius = 28, padding = 24)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(brandBadge("存", palette, 60), LinearLayout.LayoutParams(dp(60), dp(60)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        col.addView(TextView(this).apply {
            text = "需要存储权限"
            setTextColor(palette.text)
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })
        col.addView(TextView(this).apply {
            text = "OpenCode 需要访问内部存储来创建工作区（${Installer.displayWorkDir(this@MainActivity)}）并保存下载文件。\n\n授权后会自动继续启动；如果系统不再弹出授权窗口，请打开系统设置手动开启。"
            setTextColor(palette.muted)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(22))
        })
        col.addView(
            materialButton("授予存储权限", palette) {
                requestStoragePermission {
                    if (hasStoragePermission()) beginProvisioning()
                }
            },
            LinearLayout.LayoutParams(MATCH, WRAP)
        )
        col.addView(
            materialButton("打开系统设置", palette, ButtonStyle.OUTLINED) {
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
        )
        card.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        center.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
        scroll.addView(center, ViewGroup.LayoutParams(MATCH, MATCH))
        setScreen(scroll, false)
    }

    // ------------------------------------------------------------ starting screen

    private fun showStarting(message: String, keepBrowser: Boolean = false) {
        if (!keepBrowser) {
            browser?.destroy()
            browser = null
            webView = null
        } else {
            browser?.onPause()
        }
        terminalView = null
        layer = Layer.STARTING
        val palette = ThemeStore.palette(this)
        applyBars(palette)
        val screenRoot = FrameLayout(this).apply { setBackgroundColor(palette.bg) }
        val card = materialCard(palette, radius = 28, padding = 24)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        col.addView(brandBadge("O", palette, 56), LinearLayout.LayoutParams(dp(56), dp(56)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        col.addView(TextView(this).apply {
            text = "OpenCode"
            setTextColor(palette.text)
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        })
        col.addView(TextView(this).apply {
            text = "正在启动本地服务"
            setTextColor(palette.muted)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, dp(22))
        })
        col.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(withAlpha(palette.accent, 40))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        val tv = TextView(this).apply {
            this.text = message
            setTextColor(palette.text)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(4))
            minHeight = dp(44)
        }
        statusLabel = tv
        col.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(TextView(this).apply {
            text = "启动期间请保持应用在前台；超过 40 秒仍未就绪或失败时会弹出处理选项。"
            setTextColor(palette.muted)
            textSize = 12f
            gravity = Gravity.CENTER
        })
        card.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        screenRoot.addView(card, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER).apply {
            setMargins(dp(20), 0, dp(20), 0)
        })
        setScreen(screenRoot, false)
    }

    private fun status(text: String) {
        ui.post { statusLabel?.text = text }
    }

    private fun beginProvisioning() {
        if (generating) return
        if (!hasStoragePermission()) {
            if (layer != Layer.PERMISSION && password.isNotEmpty()) showPermissionScreen()
            requestStoragePermission { beginProvisioning() }
            return
        }
        generating = true
        layer = Layer.STARTING
        showStarting("正在准备运行环境…")
        Thread(Runnable {
            try {
                if (!Installer.ensureWorkDir(this)) {
                    throw IllegalStateException("无法创建 ${Installer.displayWorkDir(this)}，请授予存储权限后重试")
                }
                if (!Installer.isBaseReady(this)) {
                    Installer.installBase(this) { status(it) }
                }
                Installer.ensureBinaryLink(this)
                val bin = Installer.binary(this)
                val needBinary = !bin.exists() || Installer.binaryVersion(this) != Installer.OPENCODE_VERSION
                if (needBinary) {
                    if (BuildConfig.BUNDLED_OPENCODE) {
                        Installer.installBundledBinary(this) { status(it) }
                    } else {
                        status("正在下载 OpenCode ${Installer.OPENCODE_VERSION}（约 121 MB）…")
                        val archive = downloadOpenCode()
                        Installer.extractBinary(this, archive) { status(it) }
                        archive.delete()
                        File(filesDir, "cache").listFiles()
                            ?.filter { it.name.startsWith("opencode-") }
                            ?.forEach { it.delete() }
                    }
                }
                status("正在启动 OpenCode 服务…")
                OpenCodeServer.start(this, password)
                val opened = waitForServer(System.currentTimeMillis() + 40_000L)
                generating = false
                if (opened) ui.post { showWebView() } else ui.post { showFailure("启动超时（超过 40 秒未就绪）") }
            } catch (e: Exception) {
                generating = false
                Logs.e(this, "start", "provision failed", e)
                ui.post { showFailure(e.message ?: e.javaClass.simpleName) }
            }
        }, "opencode-provision").start()
    }

    /** Polls until the local port answers; throws early when the server process dies. */
    private fun waitForServer(deadlineMs: Long): Boolean {
        while (System.currentTimeMillis() < deadlineMs) {
            if (OpenCodeServer.portOpen()) return true
            if (!OpenCodeServer.isAlive()) {
                throw IllegalStateException("OpenCode 进程已退出\n" + serverLogTail())
            }
            Thread.sleep(250)
        }
        return OpenCodeServer.portOpen()
    }

    private fun downloadOpenCode(): File {
        val dir = File(filesDir, "cache").apply { mkdirs() }
        val out = File(dir, "opencode-${Installer.OPENCODE_VERSION}.tar.gz")
        if (out.length() > 100_000_000L && isExpectedOpenCode(out)) return out
        out.delete()
        HttpDownload.download(
            url = Installer.OPENCODE_URL,
            dest = out,
            expectedSha256 = Installer.OPENCODE_SHA256,
            maxRetries = 4,
            keepPartOnFailure = true
        ) { done, total ->
            val totalText = if (total > 0L) " / ${total / 1048576} MB" else ""
            val pct = if (total > 0L) "（${done * 100 / total}%）" else ""
            status("正在下载 OpenCode… ${done / 1048576} MB$totalText$pct（支持断点续传）")
        }
        return out
    }

    private fun isExpectedOpenCode(file: File): Boolean = runCatching {
        Installer.OPENCODE_SHA256.equals(HttpDownload.sha256(file), ignoreCase = true)
    }.getOrDefault(false)

    private fun serverLogTail(): String {
        return runCatching {
            val f = OpenCodeServer.logFile(this)
            if (!f.exists()) "" else f.readTail(2000)
        }.getOrDefault("")
    }

    private fun File.readTail(max: Int): String {
        val bytes = readBytes()
        val start = maxOf(0, bytes.size - max)
        return String(bytes, start, bytes.size - start)
    }

    private fun showFailure(reason: String) {
        if (isFinishing || isDestroyed) return
        showStarting("启动失败：$reason")
        MaterialAlertDialogBuilder(this)
            .setTitle("OpenCode 启动失败")
            .setMessage("$reason\n\n请选择：重置容器（清空 Alpine 与 OpenCode，重新初始化）或打开终端排查。")
            .setCancelable(false)
            .setPositiveButton("重置容器") { _, _ -> resetContainer() }
            .setNegativeButton("打开终端") { _, _ -> showTerminal() }
            .show()
    }

    // --------------------------------------------------------------- webview UI

    private fun showWebView() {
        if (password.isEmpty()) { showSetup(); return }
        browser?.destroy()
        val currentPalette = ThemeStore.palette(this)
        root.setBackgroundColor(currentPalette.bg)
        content.setBackgroundColor(currentPalette.bg)
        extraKeys.updatePalette(currentPalette)
        applyBars(currentPalette)
        val shell = BrowserShell(
            this,
            password,
            currentPalette,
            onPaletteChanged = { palette ->
                root.setBackgroundColor(palette.bg)
                content.setBackgroundColor(palette.bg)
                extraKeys.updatePalette(palette)
                applyBars(palette)
            },
            onRemote = { showRemoteDialog() },
            onUpdate = { checkForUpdates(false) },
            onTerminal = { showTerminal() },
            onSettings = { showSettings() },
            onDownload = { url, userAgent, contentDisposition, mimeType, _ ->
                handleDownload(url, userAgent, contentDisposition, mimeType)
            }
        )
        browser = shell
        layer = Layer.BROWSER
        webView = null
        terminalView = null
        session?.finishIfRunning()
        session = null
        setScreen(shell.view, false)
        shell.onResume()
        ui.postDelayed({ checkForUpdates(true) }, 2000)
    }

    /** Reattaches the existing browser shell after the terminal overlay. */
    private fun showBrowser() {
        layer = Layer.BROWSER
        val shell = browser
        if (shell != null) {
            setScreen(shell.view, false)
            shell.onResume()
            return
        }
        showWebView()
    }

    // --------------------------------------------------------------- settings

    private fun showSettings() {
        if (generating) {
            Toast.makeText(this, "正在处理，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        layer = Layer.SETTINGS
        browser?.onPause()
        val palette = ThemeStore.palette(this)
        applyBars(palette)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.bg)
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(24), dp(16), dp(28))
        }

        // Header row
        val backTop = materialButton("‹ 返回", palette, ButtonStyle.TEXT) { closeSettings() }
        center.addView(
            backTop,
            LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.START }
        )
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        header.addView(brandBadge("S", palette, 44), LinearLayout.LayoutParams(dp(44), dp(44)))
        val headerText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        headerText.addView(TextView(this).apply {
            text = "设置"
            setTextColor(palette.text)
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        headerText.addView(TextView(this).apply {
            text = "服务、工作区与容器"
            setTextColor(palette.muted)
            textSize = 12f
            setPadding(0, dp(2), 0, 0)
        })
        header.addView(headerText, LinearLayout.LayoutParams(WRAP, WRAP))
        center.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))

        // 1. Credentials card (tap to copy password)
        val credentialsCard = materialCard(palette, radius = 24, padding = 18).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("OpenCode", password))
                Toast.makeText(this@MainActivity, "已复制密码", Toast.LENGTH_SHORT).show()
            }
        }
        val credCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        credCol.addView(sectionTitle("远程访问凭据（点击复制密码）", palette))
        fun credentialRow(label: String, value: String, mono: Boolean = false) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
            }
            row.addView(TextView(this).apply {
                text = label
                setTextColor(palette.muted)
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(dp(52), WRAP)
            })
            row.addView(TextView(this).apply {
                text = value
                setTextColor(palette.text)
                textSize = 15f
                typeface = Typeface.create(
                    if (mono) "monospace" else "sans-serif-medium",
                    Typeface.BOLD
                )
            })
            credCol.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        credentialRow("账号", "opencode")
        credentialRow("密码", "••••••••")
        credentialsCard.addView(credCol, FrameLayout.LayoutParams(MATCH, WRAP))
        center.addView(credentialsCard, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })

        // 2. Workspace card
        val workspaceCard = materialCard(palette, radius = 24, padding = 18)
        val wsCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wsCol.addView(sectionTitle("工作区位置", palette))
        wsCol.addView(TextView(this).apply {
            text = Installer.displayWorkDir(this@MainActivity)
            setTextColor(palette.text)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, dp(8), 0, 0)
        })
        wsCol.addView(TextView(this).apply {
            text = "项目文件会显示在容器内对应的 /sdcard 路径下。"
            setTextColor(palette.muted)
            textSize = 12f
            setPadding(0, dp(4), 0, dp(12))
        })
        wsCol.addView(
            materialButton("更改工作区位置", palette, ButtonStyle.TONAL) {
                chooseWorkspace { ok ->
                    if (ok) restartServer("正在切换工作区并重启服务…")
                }
            },
            LinearLayout.LayoutParams(MATCH, WRAP)
        )
        workspaceCard.addView(wsCol, FrameLayout.LayoutParams(MATCH, WRAP))
        center.addView(workspaceCard, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })

        // 3. Password card
        val passwordCard = materialCard(palette, radius = 24, padding = 18)
        val pwCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pwCol.addView(sectionTitle("服务密码", palette))
        pwCol.addView(TextView(this).apply {
            text = "用于 WebView 自动登录和远程访问（账号 opencode）。修改后会重启服务，容器数据不受影响。"
            setTextColor(palette.muted)
            textSize = 12f
            setPadding(0, dp(8), 0, dp(14))
        })
        val p1 = materialField(palette, "新密码（至少 4 位）", password = true)
        val p2 = materialField(palette, "再次输入新密码", password = true)
        pwCol.addView(p1.layout, LinearLayout.LayoutParams(MATCH, WRAP))
        pwCol.addView(p2.layout, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
        pwCol.addView(
            materialButton("保存密码并重启服务", palette) {
                val a = p1.text()
                val b = p2.text()
                if (a != a.trim()) {
                    Toast.makeText(this@MainActivity, "密码首尾不能有空格", Toast.LENGTH_SHORT).show(); return@materialButton
                }
                if (a.length < 4) {
                    Toast.makeText(this@MainActivity, "密码至少 4 位", Toast.LENGTH_SHORT).show(); return@materialButton
                }
                if (a != b) {
                    Toast.makeText(this@MainActivity, "两次输入不一致", Toast.LENGTH_SHORT).show(); return@materialButton
                }
                Installer.setPassword(this@MainActivity, a)
                password = a
                restartServer("正在应用新密码并重启服务…")
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) }
        )
        passwordCard.addView(pwCol, FrameLayout.LayoutParams(MATCH, WRAP))
        center.addView(passwordCard, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })

        // 4. Container maintenance card
        val maintCard = materialCard(palette, radius = 24, padding = 18)
        val maintCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        maintCol.addView(sectionTitle("容器维护", palette))
        maintCol.addView(
            materialButton("仅重启 OpenCode 服务", palette, ButtonStyle.OUTLINED) {
                restartServer("正在重启 OpenCode 服务…")
            },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) }
        )
        val resetButton = materialButton("重置容器", palette, ButtonStyle.OUTLINED) {
            confirmResetContainer()
        }.apply { setTextColor(palette.danger) }
        maintCol.addView(
            resetButton,
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
        )
        maintCol.addView(TextView(this).apply {
            text = "重置会删除 Alpine 环境与 OpenCode 程序并重新下载/解压；密码与 ${Installer.displayWorkDir(this@MainActivity)} 项目文件夹保留。"
            setTextColor(palette.muted)
            textSize = 12f
            setPadding(0, dp(12), 0, 0)
        })
        maintCard.addView(maintCol, FrameLayout.LayoutParams(MATCH, WRAP))
        center.addView(maintCard, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })

        center.addView(
            materialButton("返回浏览器", palette, ButtonStyle.TEXT) { closeSettings() },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) }
        )

        scroll.addView(center, ViewGroup.LayoutParams(MATCH, MATCH))
        setScreen(scroll, false)
    }

    private fun closeSettings() {
        layer = Layer.BROWSER
        showBrowser()
    }

    private fun confirmResetContainer() {
        if (generating) {
            Toast.makeText(this, "正在处理，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("重置容器")
            .setMessage(
                "将删除 Alpine 运行环境与 OpenCode 程序/二进制文件，然后重新下载或解压。\n" +
                    "密码与 ${Installer.displayWorkDir(this)} 项目文件夹不会清除。确定吗？"
            )
            .setPositiveButton("重置") { _, _ -> resetContainer() }
            .setNegativeButton("取消", null)
            .show()
    }

    /** Wipes the container (including the opencode binary) and provisions it again. */
    private fun resetContainer() {
        if (generating) return
        generating = true
        finishTerminalSession()
        browser?.destroy()
        browser = null
        webView = null
        layer = Layer.STARTING
        showStarting("正在重置容器…")
        Thread(Runnable {
            try {
                Installer.resetContainer(this)
                generating = false
                ui.post { beginProvisioning() }
            } catch (e: Exception) {
                generating = false
                Logs.e(this, "start", "reset failed", e)
                ui.post { showFailure("重置失败：${e.message}") }
            }
        }, "opencode-reset").start()
    }

    private fun restartServer(message: String) {
        if (generating) {
            Toast.makeText(this, "正在处理，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        generating = true
        showStarting(message, keepBrowser = true)
        Thread(Runnable {
            try {
                if (!Installer.ensureWorkDir(this)) {
                    throw IllegalStateException("无法创建 ${Installer.displayWorkDir(this)}，请授予存储权限后重试")
                }
                Installer.ensureBinaryLink(this)
                OpenCodeServer.restart(this, password)
                val ready = waitForServer(System.currentTimeMillis() + 40_000L)
                generating = false
                ui.post {
                    if (ready) {
                        val shell = browser
                        if (shell != null) {
                            shell.updatePassword(password)
                            showBrowser()
                        } else {
                            showWebView()
                        }
                    } else {
                        showFailure("启动超时（超过 40 秒未就绪）")
                    }
                }
            } catch (e: Exception) {
                generating = false
                Logs.e(this, "start", "restart service failed", e)
                ui.post { showFailure(e.message ?: e.javaClass.simpleName) }
            }
        }, "opencode-restart").start()
    }

    private fun finishTerminalSession() {
        session?.finishIfRunning()
        session = null
        terminalView = null
        extraKeys.reset()
    }

    /**
     * Leaves the terminal without tearing down a healthy server. Only when the
     * service is really gone does it restart just the process (container is kept).
     */
    private fun returnFromTerminal() {
        finishTerminalSession()
        if (OpenCodeServer.portOpen()) {
            if (browser != null) showBrowser() else showWebView()
            return
        }
        if (generating) return
        generating = true
        showStarting("正在连接 OpenCode 服务…", keepBrowser = true)
        Thread(Runnable {
            try {
                var ready = false
                val probeEnd = System.currentTimeMillis() + 1500L
                while (System.currentTimeMillis() < probeEnd) {
                    if (OpenCodeServer.portOpen()) { ready = true; break }
                    if (!OpenCodeServer.isAlive()) break
                    Thread.sleep(150)
                }
                if (!ready) {
                    status("正在重启 OpenCode 服务…")
                    if (!Installer.ensureWorkDir(this)) {
                        throw IllegalStateException("无法创建 ${Installer.displayWorkDir(this)}，请授予存储权限后重试")
                    }
                    Installer.ensureBinaryLink(this)
                    OpenCodeServer.restart(this, password)
                    ready = waitForServer(System.currentTimeMillis() + 40_000L)
                }
                generating = false
                ui.post {
                    if (ready) {
                        val shell = browser
                        if (shell != null) {
                            shell.updatePassword(password)
                            showBrowser()
                        } else {
                            showWebView()
                        }
                    } else {
                        showFailure("启动超时（超过 40 秒未就绪）")
                    }
                }
            } catch (e: Exception) {
                generating = false
                Logs.e(this, "start", "reconnect service failed", e)
                ui.post { showFailure(e.message ?: e.javaClass.simpleName) }
            }
        }, "opencode-reconnect").start()
    }

    // --------------------------------------------------------------- app update

    private fun checkForUpdates(silent: Boolean) {
        if (checkingUpdate) return
        val prefs = getSharedPreferences("updater", MODE_PRIVATE)
        if (silent) {
            val last = prefs.getLong("last_check", 0L)
            if (System.currentTimeMillis() - last < 6 * 3600 * 1000L) return
        }
        checkingUpdate = true
        Thread(Runnable {
            val result = runCatching { UpdateChecker.fetch() }
            ui.post {
                checkingUpdate = false
                prefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
                val info = result.getOrNull()
                if (info != null && info.versionCode > BuildConfig.APP_VERSION_CODE) {
                    promptUpdate(info)
                } else if (!silent) {
                    val err = result.exceptionOrNull()
                    val msg = when {
                        err != null -> "检查更新失败：${err.message}"
                        info == null -> "检查更新失败"
                        else -> "已是最新版本（${BuildConfig.APP_VERSION_NAME}，build ${BuildConfig.APP_VERSION_CODE}）"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }, "update-check").start()
    }

    private fun promptUpdate(info: UpdateChecker.UpdateInfo) {
        MaterialAlertDialogBuilder(this)
            .setTitle("发现新版本")
            .setMessage(
                "当前版本 ${BuildConfig.APP_VERSION_NAME}（build ${BuildConfig.APP_VERSION_CODE}）\n" +
                    "新版本 ${info.versionName}（build ${info.versionCode}）\n\n" +
                    "更新会下载并安装新的 APK，不会影响已有容器与密码。"
            )
            .setPositiveButton("立即更新") { _, _ -> startUpdateDownload(info) }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun startUpdateDownload(info: UpdateChecker.UpdateInfo) {
        val dir = File(filesDir, "updates").apply { mkdirs() }
        val apk = File(dir, "update-${info.versionCode}.apk")
        if (UpdateChecker.isValidApk(this, apk, info.versionCode, info.sha256)) {
            installUpdate(apk)
            return
        }
        apk.delete()
        val palette = ThemeStore.palette(this)
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(withAlpha(palette.accent, 40))
        }
        val label = TextView(this).apply {
            text = "0%"
            setTextColor(palette.text)
            textSize = 13f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(4))
            addView(label, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("正在下载更新")
            .setView(box)
            .setCancelable(false)
            .create()
        dialog.show()
        Thread(Runnable {
            try {
                UpdateChecker.download(info, apk) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100).toInt() else 0
                    val msg = if (total > 0) {
                        "${done / 1048576} MB / ${total / 1048576} MB（$pct%，支持断点续传）"
                    } else {
                        "${done / 1048576} MB（支持断点续传）"
                    }
                    ui.post {
                        bar.progress = pct
                        label.text = msg
                    }
                }
                if (!UpdateChecker.isValidApk(this, apk, info.versionCode, info.sha256)) {
                    apk.delete()
                    File(apk.parentFile, apk.name + ".part").delete()
                    throw IllegalStateException("下载的 APK 校验失败")
                }
                ui.post {
                    dialog.dismiss()
                    installUpdate(apk)
                }
            } catch (e: Exception) {
                Logs.e(this, "update", "download failed", e)
                val part = File(apk.parentFile, apk.name + ".part")
                val keep = if (part.isFile && part.length() > 0) "，已保留断点，重试可续传" else ""
                ui.post {
                    dialog.dismiss()
                    Toast.makeText(this, "更新下载失败：${e.message}$keep", Toast.LENGTH_LONG).show()
                }
            }
        }, "update-download").start()
    }

    private fun canInstallUpdates(): Boolean =
        Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()

    private fun installUpdate(apk: File) {
        if (!canInstallUpdates()) {
            pendingUpdateApk = apk.absolutePath
            getSharedPreferences("updater", MODE_PRIVATE).edit()
                .putString("pending_apk", apk.absolutePath).apply()
            Toast.makeText(this, "请允许本应用安装未知应用，返回后会自动继续安装", Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            }
            return
        }
        pendingUpdateApk = null
        getSharedPreferences("updater", MODE_PRIVATE).edit().remove("pending_apk").apply()
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Logs.e(this, "update", "install intent failed", e)
            Toast.makeText(this, "无法打开安装器：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ----------------------------------------------------------- web downloads

    private fun handleDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val scheme = Uri.parse(url).scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            Toast.makeText(this, "暂不支持此类型的下载链接", Toast.LENGTH_SHORT).show()
            return
        }
        val external = DownloadSupport.externalDownloaders(this)
        if (external.isEmpty()) {
            startBuiltInDownload(url, userAgent, contentDisposition, mimeType)
            return
        }
        val labels = ArrayList<String>()
        labels.add("内置下载器（保存到 /sdcard/Download）")
        val usedLabels = HashSet<String>()
        external.forEach { ext ->
            var label = ext.label
            if (!usedLabels.add(label)) label = "${ext.label}（${ext.packageName}）"
            labels.add(label)
        }
        val palette = ThemeStore.palette(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(8))
        }
        content.addView(TextView(this).apply {
            text = url
            setTextColor(palette.muted)
            textSize = 12f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        val actions = ArrayList<com.google.android.material.button.MaterialButton>()
        labels.forEachIndexed { index, label ->
            val button = materialButton(label, palette, ButtonStyle.TONAL) {}.apply {
                setOnClickListener(null)
            }
            actions.add(button)
            content.addView(
                button,
                LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    topMargin = dp(if (index == 0) 14 else 8)
                }
            )
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("选择下载方式")
            .setView(content)
            .setNegativeButton("取消", null)
            .create()
        actions.forEachIndexed { index, button ->
            button.setOnClickListener {
                dialog.dismiss()
                if (index == 0) {
                    startBuiltInDownload(url, userAgent, contentDisposition, mimeType)
                } else {
                    val ext = external[index - 1]
                    if (!DownloadSupport.launchExternal(this, ext.packageName, url)) {
                        Toast.makeText(
                            this,
                            "无法调起 ${ext.label}，改用内置下载器",
                            Toast.LENGTH_LONG
                        ).show()
                        startBuiltInDownload(url, userAgent, contentDisposition, mimeType)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun startBuiltInDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val started = requestStoragePermission {
            startBuiltInDownloadNow(url, userAgent, contentDisposition, mimeType)
        }
        if (!started) return
    }

    private fun startBuiltInDownloadNow(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.isDirectory && !dir.mkdirs()) {
            Toast.makeText(this, "无法创建下载目录 /sdcard/Download", Toast.LENGTH_LONG).show()
            return
        }
        val fileName = DownloadSupport.fileName(url, contentDisposition, mimeType)
        val dest = DownloadSupport.uniqueFile(dir, fileName)
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(dest.extension.lowercase(Locale.ROOT))
            ?: "*/*"

        val palette = ThemeStore.palette(this)
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(withAlpha(palette.accent, 40))
        }
        val nameLabel = TextView(this).apply {
            text = dest.name
            setTextColor(palette.text)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        val label = TextView(this).apply {
            text = "准备下载…"
            setTextColor(palette.muted)
            textSize = 13f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(4))
            addView(nameLabel, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(label, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
            addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("正在下载")
            .setView(box)
            .setCancelable(false)
            .create()
        dialog.show()
        Thread(Runnable {
            try {
                HttpDownload.download(
                    url = url,
                    dest = dest,
                    expectedSha256 = null,
                    maxRetries = 3,
                    keepPartOnFailure = false,
                    userAgent = userAgent
                ) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100).toInt() else 0
                    val msg = if (total > 0) {
                        "${done / 1048576} MB / ${total / 1048576} MB（$pct%）"
                    } else {
                        "${done / 1048576} MB"
                    }
                    ui.post {
                        if (dialog.isShowing) {
                            bar.progress = pct
                            label.text = msg
                        }
                    }
                }
                ui.post {
                    dialog.dismiss()
                    showDownloadComplete(dest, resolvedMime)
                }
            } catch (e: Exception) {
                Logs.e(this, "download", "built-in download failed", e)
                ui.post {
                    dialog.dismiss()
                    Toast.makeText(this, "下载失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }, "browser-download").start()
    }

    private fun showDownloadComplete(file: File, mimeType: String) {
        val sizeText = if (file.length() >= 1048576L) {
            "${file.length() / 1048576} MB"
        } else {
            "${(file.length() + 1023) / 1024} KB"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("下载完成")
            .setMessage("已保存到：\n${Installer.displayPath(file)}\n\n大小：$sizeText")
            .setPositiveButton("打开") { _, _ -> openDownloadedFile(file, mimeType) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun openDownloadedFile(file: File, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val type = mimeType.takeIf { it.isNotBlank() && it != "*/*" } ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, type)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开文件：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun lanAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filter { !it.isLoopbackAddress && it.hostAddress?.contains(':') == false }
            .mapNotNull { it.hostAddress }
            .distinct()
    }.getOrDefault(emptyList())

    private fun showRemoteDialog() {
        val ips = lanAddresses()
        val msg = if (ips.isEmpty()) "（未检测到局域网地址）" else ips.joinToString("\n") { "http://$it:4096" }
        MaterialAlertDialogBuilder(this)
            .setTitle("远程访问")
            .setMessage(msg)
            .setPositiveButton("复制") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("OpenCode", msg))
                Toast.makeText(this, "已复制地址", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    // ------------------------------------------------------------------ terminal

    private fun showTerminal() {
        Installer.ensureWorkDir(this)
        Installer.ensureBinaryLink(this)
        browser?.onPause()
        layer = Layer.TERMINAL
        val palette = ThemeStore.palette(this)
        val args = ProotLauncher.terminalArgs(this)
        val env = ProotLauncher.env(this)
        val view = TerminalView(this, null).apply {
            // Termux sets android:focusableInTouchMode="true" on its TerminalView. Without
            // it requestFocus() fails, onCreateInputConnection() is never called and the IME
            // shows up while every committed character is dropped.
            isFocusable = true
            isFocusableInTouchMode = true
            setTerminalViewClient(this@MainActivity)
            setTextSize((13 * resources.displayMetrics.scaledDensity).toInt().coerceIn(18, 72))
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(palette.surface)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val backBtn = materialButton("‹ 终端 · 返回", palette, ButtonStyle.TEXT) {
            returnFromTerminal()
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        bar.addView(backBtn, LinearLayout.LayoutParams(0, WRAP, 1f))
        val resetBtn = materialButton("重置容器", palette, ButtonStyle.TEXT) {
            confirmResetContainer()
        }.apply { setTextColor(palette.danger) }
        bar.addView(resetBtn, LinearLayout.LayoutParams(WRAP, WRAP))
        column.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        column.addView(view, LinearLayout.LayoutParams(MATCH, 0, 1f))
        terminalView = view
        extraKeys.reset()
        setScreen(column, true)
        val s = TerminalSession(args[0], filesDir.absolutePath, args, env, 2000, this)
        session = s
        view.attachSession(s)
        view.requestFocus()
        view.postDelayed({ requestKeyboard() }, 350)
    }

    private var lastBackHandledAt = 0L

    private fun handleBackPressed() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastBackHandledAt < 150L) return
        lastBackHandledAt = now
        when (layer) {
            Layer.SETTINGS -> {
                closeSettings()
                return
            }
            Layer.TERMINAL -> {
                returnFromTerminal()
                return
            }
            Layer.BROWSER -> {
                if (browser?.onBack() == true) return
            }
            Layer.STARTING, Layer.SETUP, Layer.PERMISSION -> {}
        }
        moveTaskToBack(true)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            (layer == Layer.SETTINGS || layer == Layer.TERMINAL)
        ) {
            if (event.action == KeyEvent.ACTION_UP) handleBackPressed()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onBackPressed() {
        handleBackPressed()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_STORAGE) return
        storageRequestInFlight = false
        val action = pendingStorageAction
        pendingStorageAction = null
        if (hasStoragePermission()) {
            Installer.ensureWorkDir(this)
            action?.invoke()
        } else {
            Toast.makeText(
                this,
                "需要存储权限才能使用工作区和下载目录",
                Toast.LENGTH_LONG
            ).show()
            if (layer == Layer.STARTING) showPermissionScreen()
        }
    }

    override fun onResume() {
        super.onResume()
        browser?.onResume()
        if (layer == Layer.PERMISSION && hasStoragePermission()) {
            beginProvisioning()
        }
        val updaterPrefs = getSharedPreferences("updater", MODE_PRIVATE)
        val pending = pendingUpdateApk ?: updaterPrefs.getString("pending_apk", null)
        if (pending != null && canInstallUpdates()) {
            val file = File(pending)
            pendingUpdateApk = null
            updaterPrefs.edit().remove("pending_apk").apply()
            if (file.isFile) installUpdate(file)
        }
    }

    override fun onPause() {
        browser?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        browser?.destroy()
        browser = null
        session?.finishIfRunning()
        super.onDestroy()
    }

    // ------------------------------------------------------ terminal client glue

    private fun imm(): InputMethodManager =
        getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    /**
     * Brings the soft keyboard up on tap. Termux passes flags 0 (not SHOW_IMPLICIT),
     * which several IMEs otherwise ignore. If the first request is ignored we fall
     * back to toggleSoftInput(SHOW_FORCED), but only when the IME is not visible.
     */
    private fun requestKeyboard() {
        val view = terminalView ?: return
        view.requestFocus()
        if (imeVisible) return
        view.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val imm = imm()
            imm.showSoftInput(view, 0)
            view.postDelayed({
                if (!isFinishing && !isDestroyed && !imeVisible) {
                    imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
                }
            }, 250)
        }, 60)
    }

    private fun toggleKeyboard() {
        val view = terminalView ?: return
        val imm = imm()
        if (imm.isActive(view) && imeVisible) {
            imm.hideSoftInputFromWindow(view.windowToken, 0)
        } else {
            view.requestFocus()
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && terminalView != null && !imeVisible) {
            terminalView?.postDelayed({ requestKeyboard() }, 150)
        }
    }

    override fun onTextChanged(changedSession: TerminalSession) {
        terminalView?.onScreenUpdated()
    }
    override fun onTitleChanged(changedSession: TerminalSession) {}
    override fun onSessionFinished(finishedSession: TerminalSession) {
        if (finishedSession !== session) return
        session = null
        Logs.i(this, "session", "terminal session finished, exit=${finishedSession.exitStatus}")
    }
    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("terminal", text))
    }
    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val target = session ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(this).toString()
        val bytes = text.toByteArray(Charsets.UTF_8)
        target.write(bytes, 0, bytes.size)
    }
    override fun onBell(session: TerminalSession) {}
    override fun onColorsChanged(session: TerminalSession) {}
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun setTerminalShellPid(session: TerminalSession, pid: Int) {}
    override fun getTerminalCursorStyle(): Int = TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
    override fun logError(tag: String, message: String) { Logs.e(this, tag, message) }
    override fun logWarn(tag: String, message: String) { Logs.w(this, tag, message) }
    override fun logInfo(tag: String, message: String) { Logs.i(this, tag, message) }
    override fun logDebug(tag: String, message: String) {}
    override fun logVerbose(tag: String, message: String) {}
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { Logs.e(this, tag, message, e) }
    override fun logStackTrace(tag: String, e: Exception) { Logs.e(this, tag, "stack", e) }

    override fun onSingleTapUp(e: MotionEvent) {
        requestKeyboard()
    }
    override fun onScale(scale: Float): Float = 1f
    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    override fun shouldEnforceCharBasedInput(): Boolean = true
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false
    override fun onLongPress(event: MotionEvent): Boolean = false
    override fun readControlKey(): Boolean = extraKeys.readCtrl()
    override fun readAltKey(): Boolean = extraKeys.readAlt()
    override fun readShiftKey(): Boolean = extraKeys.readShift()
    override fun readFnKey(): Boolean = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean = false
    override fun onEmulatorSet() {}

    override fun onExtraKey(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session?.write(bytes, 0, bytes.size)
    }
    override fun onCtrlStateChanged(active: Boolean) {}
    override fun onAltStateChanged(active: Boolean) {}
    override fun onShiftStateChanged(active: Boolean) {}
    override fun onKeyboardToggle() {
        toggleKeyboard()
    }

    companion object {
        private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        private const val REQUEST_STORAGE = 1
    }
}
