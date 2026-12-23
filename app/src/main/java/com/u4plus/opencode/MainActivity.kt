package com.u4plus.opencode

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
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
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.termux.terminal.TerminalEmulator
import java.security.MessageDigest
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.io.File
import java.net.HttpURLConnection
import java.net.NetworkInterface
import java.net.URL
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

    /** Native interaction layers, from top (foreground) to bottom. */
    private enum class Layer { SETUP, STARTING, BROWSER, SETTINGS, TERMINAL }
    private var layer = Layer.SETUP
    private var imeVisible = false
    private val visibleFrame = Rect()

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Palette(ThemeStore.isDark(this))
        root = FrameLayout(this).apply { setBackgroundColor(palette.bg) }
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }
        content = FrameLayout(this).apply { setBackgroundColor(palette.bg) }
        extraKeys = ExtraKeysBar(this).apply {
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
        applyBars(palette)
        // Track IME visibility so a tap can reopen the keyboard without toggling it away.
        root.viewTreeObserver.addOnGlobalLayoutListener {
            root.getWindowVisibleDisplayFrame(visibleFrame)
            val screenHeight = resources.displayMetrics.heightPixels
            imeVisible = screenHeight - visibleFrame.bottom > screenHeight * 0.15
        }
        password = Installer.password(this) ?: ""
        askStoragePermission()
        if (password.isEmpty()) showSetup() else beginProvisioning()
    }

    private fun askStoragePermission() {
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1
            )
        }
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun passwordField(palette: Palette, hintText: String): EditText = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        setTextColor(palette.text)
        setHintTextColor(palette.muted)
        textSize = 14f
        isSingleLine = true
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(palette.surfaceAlt, dp(14), palette.border, dp(1))
    }

    // ---------------------------------------------------------------- setup screen

    private fun showSetup() {
        layer = Layer.SETUP
        browser?.destroy()
        browser = null
        webView = null
        terminalView = null
        statusLabel = null
        val palette = Palette(ThemeStore.isDark(this))
        applyBars(palette)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.bg)
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(22))
            background = rounded(palette.surface, dp(22), palette.border, dp(1))
        }
        card.addView(TextView(this).apply {
            text = "OpenCode"
            setTextColor(palette.accent)
            textSize = 28f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        card.addView(TextView(this).apply {
            text = "OpenCode for Android"
            setTextColor(palette.muted)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(18))
        })
        card.addView(TextView(this).apply {
            text = "首次使用请设定 OpenCode 服务密码。\n远程访问时使用：账号 opencode + 该密码。"
            setTextColor(palette.text)
            textSize = 14f
            gravity = Gravity.CENTER
        })
        val p1 = passwordField(palette, "设定密码（至少 4 位）")
        val p2 = passwordField(palette, "再次输入确认")
        card.addView(p1, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(18) })
        card.addView(p2, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        card.addView(TextView(this).apply {
            text = "设置密码并启动"
            gravity = Gravity.CENTER
            setTextColor(palette.onAccent)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = ripple(palette.accent, dp(14), withAlpha(palette.onAccent, 40))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val a = p1.text.toString()
                val b = p2.text.toString()
                if (a != a.trim()) {
                    Toast.makeText(this@MainActivity, "密码首尾不能有空格", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                if (a.length < 4) {
                    Toast.makeText(this@MainActivity, "密码至少 4 位", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                if (a != b) {
                    Toast.makeText(this@MainActivity, "两次输入不一致", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                Installer.setPassword(this@MainActivity, a)
                password = a
                beginProvisioning()
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })
        card.addView(TextView(this).apply {
            text = "密码只保存在本机；之后可在右上角 ⋯ → 设置 中修改并重启服务。"
            setTextColor(palette.muted)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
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
        val palette = Palette(ThemeStore.isDark(this))
        applyBars(palette)
        val screenRoot = FrameLayout(this).apply { setBackgroundColor(palette.bg) }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(24), dp(22), dp(22))
            background = rounded(palette.surface, dp(22), palette.border, dp(1))
        }
        card.addView(TextView(this).apply {
            text = "OpenCode"
            setTextColor(palette.accent)
            textSize = 28f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        card.addView(TextView(this).apply {
            text = "启动中"
            setTextColor(palette.text)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(14))
        })
        card.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(palette.accent)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        val tv = TextView(this).apply {
            this.text = message
            setTextColor(palette.text)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(6))
            minHeight = dp(40)
        }
        statusLabel = tv
        card.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
        card.addView(TextView(this).apply {
            text = "启动中界面会保持显示；超过 40 秒仍未就绪或启动失败会弹出选项。"
            setTextColor(palette.muted)
            textSize = 12f
            gravity = Gravity.CENTER
        })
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
        generating = true
        layer = Layer.STARTING
        showStarting("正在准备运行环境…")
        Thread(Runnable {
            try {
                if (!Installer.ensureWorkDir(this)) {
                    throw IllegalStateException("无法创建 /sdcard/opencode，请授予存储权限后重试")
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
        val tmp = File(dir, out.name + ".part")
        val conn = URL(Installer.OPENCODE_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        conn.connect()
        if (conn.responseCode !in 200..299) throw IllegalStateException("下载失败 HTTP ${conn.responseCode}")
        val total = conn.contentLength.toLong()
        val digest = MessageDigest.getInstance("SHA-256")
        conn.inputStream.use { input ->
            tmp.outputStream().use { output ->
                val buf = ByteArray(128 * 1024)
                var done = 0L
                var last = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    done += n
                    if (done - last > 2_000_000L) {
                        last = done
                        val pct = if (total > 0) " (${done * 100 / total}%)" else ""
                        status("正在下载 OpenCode… ${done / 1048576} MB$pct")
                    }
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!Installer.OPENCODE_SHA256.equals(actual, ignoreCase = true)) {
            tmp.delete()
            throw IllegalStateException("OpenCode 校验失败（SHA-256 不匹配）")
        }
        if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
        return out
    }

    private fun isExpectedOpenCode(file: File): Boolean = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        Installer.OPENCODE_SHA256.equals(actual, ignoreCase = true)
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
        AlertDialog.Builder(this)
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
        val shell = BrowserShell(
            this,
            password,
            ThemeStore.isDark(this),
            onPaletteChanged = { palette ->
                root.setBackgroundColor(palette.bg)
                content.setBackgroundColor(palette.bg)
                applyBars(palette)
            },
            onRemote = { showRemoteDialog() },
            onUpdate = { checkForUpdates(false) },
            onTerminal = { showTerminal() },
            onSettings = { showSettings() }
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
        val palette = Palette(ThemeStore.isDark(this))
        applyBars(palette)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(palette.bg)
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(22))
            background = rounded(palette.surface, dp(22), palette.border, dp(1))
        }
        card.addView(TextView(this).apply {
            text = "设置"
            setTextColor(palette.accent)
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        card.addView(TextView(this).apply {
            text = "修改服务密码、重启服务或重置容器。"
            setTextColor(palette.muted)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(16))
        })
        card.addView(TextView(this).apply {
            text = "密码用于 WebView 自动登录和远程访问（账号 opencode）。修改后会重启 OpenCode 服务，容器数据不受影响。"
            setTextColor(palette.text)
            textSize = 14f
            gravity = Gravity.CENTER
        })

        // Masked credentials card: shows account and masked password, tap to copy the password only.
        val credentials = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            background = ripple(palette.surfaceAlt, dp(16), withAlpha(palette.text, 24), palette.border, dp(1))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("OpenCode", password))
                Toast.makeText(this@MainActivity, "已复制密码", Toast.LENGTH_SHORT).show()
            }
        }
        credentials.addView(TextView(this).apply {
            text = "远程访问凭据"
            setTextColor(palette.muted)
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        })
        fun credentialRow(label: String, value: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
            }
            row.addView(TextView(this).apply {
                text = label
                setTextColor(palette.muted)
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(dp(48), WRAP)
            })
            row.addView(TextView(this).apply {
                text = value
                setTextColor(palette.text)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            })
            credentials.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        credentialRow("账号", "opencode")
        credentialRow("密码", "••••••••")
        credentials.addView(TextView(this).apply {
            text = "点击复制密码"
            setTextColor(palette.accent)
            textSize = 11f
            setPadding(0, dp(8), 0, 0)
        })
        card.addView(credentials, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) })

        val p1 = passwordField(palette, "新密码（至少 4 位）")
        val p2 = passwordField(palette, "再次输入新密码")
        card.addView(p1, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(18) })
        card.addView(p2, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        card.addView(TextView(this).apply {
            text = "保存密码并重启服务"
            gravity = Gravity.CENTER
            setTextColor(palette.onAccent)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = ripple(palette.accent, dp(14), withAlpha(palette.onAccent, 40))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val a = p1.text.toString()
                val b = p2.text.toString()
                if (a != a.trim()) {
                    Toast.makeText(this@MainActivity, "密码首尾不能有空格", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                if (a.length < 4) {
                    Toast.makeText(this@MainActivity, "密码至少 4 位", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                if (a != b) {
                    Toast.makeText(this@MainActivity, "两次输入不一致", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                Installer.setPassword(this@MainActivity, a)
                password = a
                restartServer("正在应用新密码并重启服务…")
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })

        card.addView(TextView(this).apply {
            text = "仅重启 OpenCode 服务"
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            textSize = 14f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = ripple(palette.surfaceAlt, dp(14), withAlpha(palette.text, 24), palette.border, dp(1))
            isClickable = true
            isFocusable = true
            setOnClickListener { restartServer("正在重启 OpenCode 服务…") }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        card.addView(TextView(this).apply {
            text = "重置容器"
            gravity = Gravity.CENTER
            setTextColor(palette.danger)
            textSize = 14f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = ripple(palette.surfaceAlt, dp(14), withAlpha(palette.danger, 24), palette.border, dp(1))
            isClickable = true
            isFocusable = true
            setOnClickListener { confirmResetContainer() }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        card.addView(TextView(this).apply {
            text = "返回"
            gravity = Gravity.CENTER
            setTextColor(palette.muted)
            textSize = 14f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = ripple(Color.TRANSPARENT, dp(14), withAlpha(palette.text, 24))
            isClickable = true
            isFocusable = true
            setOnClickListener { closeSettings() }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })

        card.addView(TextView(this).apply {
            text = "重置容器会删除 Alpine 环境与 OpenCode 程序并重新下载/解压；\n密码与 /sdcard/opencode 项目文件夹保留。"
            setTextColor(palette.muted)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        center.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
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
        AlertDialog.Builder(this)
            .setTitle("重置容器")
            .setMessage(
                "将删除 Alpine 运行环境与 OpenCode 程序/二进制文件，然后重新下载或解压。\n" +
                    "密码与 /sdcard/opencode 项目文件夹不会清除。确定吗？"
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
                    throw IllegalStateException("无法创建 /sdcard/opencode，请授予存储权限后重试")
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
                        throw IllegalStateException("无法创建 /sdcard/opencode，请授予存储权限后重试")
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
        AlertDialog.Builder(this)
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
        if (UpdateChecker.isValidApk(this, apk, info.versionCode)) {
            installUpdate(apk)
            return
        }
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        val label = TextView(this).apply {
            text = "0%"
            setTextColor(Color.parseColor("#CCCCCC"))
            textSize = 13f
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
            addView(label, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val dialog = AlertDialog.Builder(this)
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
                        "${done / 1048576} MB / ${total / 1048576} MB（$pct%）"
                    } else {
                        "${done / 1048576} MB"
                    }
                    ui.post {
                        bar.progress = pct
                        label.text = msg
                    }
                }
                if (!UpdateChecker.isValidApk(this, apk, info.versionCode)) {
                    throw IllegalStateException("下载的 APK 校验失败")
                }
                ui.post {
                    dialog.dismiss()
                    installUpdate(apk)
                }
            } catch (e: Exception) {
                Logs.e(this, "update", "download failed", e)
                apk.delete()
                ui.post {
                    dialog.dismiss()
                    Toast.makeText(this, "更新下载失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }, "update-download").start()
    }

    private fun installUpdate(apk: File) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "请允许本应用安装未知应用，返回后再次点击更新即可", Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            }
            return
        }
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
        AlertDialog.Builder(this)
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
        val palette = Palette(ThemeStore.isDark(this))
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
            setPadding(dp(10), dp(4), dp(4), dp(4))
        }
        bar.addView(TextView(this).apply {
            text = "‹ 终端 · 返回"
            setTextColor(palette.accent)
            textSize = 14f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { returnFromTerminal() }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(TextView(this).apply {
            text = "重置容器"
            setTextColor(palette.danger)
            textSize = 14f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { confirmResetContainer() }
        })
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

    override fun onBackPressed() {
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
            Layer.STARTING, Layer.SETUP -> {}
        }
        moveTaskToBack(true)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            Installer.ensureWorkDir(this)
        }
    }

    override fun onResume() {
        super.onResume()
        browser?.onResume()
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
    }
}
