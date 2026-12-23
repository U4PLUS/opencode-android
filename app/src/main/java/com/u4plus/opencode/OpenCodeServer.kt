package com.u4plus.opencode

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Owns the single background `opencode serve` process running inside PRoot. */
object OpenCodeServer {
    private var process: Process? = null

    private fun pidFile(context: Context): File =
        File(context.filesDir, "rootfs/root/.opencode/server.pid")

    private fun readGuestPid(context: Context): Int? = runCatching {
        pidFile(context).readText().trim().toInt()
    }.getOrNull()?.takeIf { it > 1 }

    private fun isOpencodePid(pid: Int): Boolean = runCatching {
        File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8).contains("opencode")
    }.getOrDefault(false)

    private fun signal(pid: Int, signal: Int) {
        runCatching { Os.kill(pid, signal) }
    }

    @Synchronized
    fun start(context: Context, password: String) {
        if (process?.isAlive == true && portOpen()) return
        restart(context, password)
    }

    /** Stops any existing server (bounded) and launches a fresh one with the given password. */
    @Synchronized
    fun restart(context: Context, password: String) {
        stopLocked(context)
        if (portOpen()) {
            throw IllegalStateException("旧服务仍占用 4096 端口，请稍后重试或重置容器")
        }
        launchLocked(context, password)
    }

    @Synchronized
    fun stop(context: Context) {
        stopLocked(context)
    }

    private fun stopLocked(context: Context) {
        val p = process
        val pid = readGuestPid(context)
        if (pid != null && isOpencodePid(pid)) signal(pid, OsConstants.SIGTERM)
        if (p != null) {
            runCatching { p.destroy() }
            val exited = runCatching { p.waitFor(1500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                runCatching { p.destroyForcibly() }
                runCatching { p.waitFor(800, TimeUnit.MILLISECONDS) }
            }
        }
        process = null
        waitPortClosed(10, 150)
        val latest = readGuestPid(context) ?: pid
        if (portOpen() && latest != null && isOpencodePid(latest)) {
            signal(latest, OsConstants.SIGKILL)
            waitPortClosed(10, 150)
        }
        pidFile(context).delete()
    }

    private fun waitPortClosed(attempts: Int, delayMs: Long) {
        var i = 0
        while (i < attempts && portOpen()) {
            try {
                Thread.sleep(delayMs)
            } catch (_: InterruptedException) {
                break
            }
            i++
        }
    }

    private fun launchLocked(context: Context, password: String) {
        val logDir = File(context.filesDir, "logs").apply { mkdirs() }
        val log = File(logDir, "opencode-server.log")
        val pb = ProcessBuilder(*ProotLauncher.serverArgs(context, password))
        val env = pb.environment()
        env.clear()
        ProotLauncher.env(context).forEach { entry ->
            val i = entry.indexOf('=')
            if (i > 0) env[entry.substring(0, i)] = entry.substring(i + 1)
        }
        // Keep PRoot scratch files separate so a terminal session cannot interfere.
        env["PROOT_TMP_DIR"] = File(context.filesDir, "tmp-server").apply { mkdirs() }.absolutePath
        pb.directory(File(context.filesDir, "rootfs"))
        pb.redirectErrorStream(true)
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        pidFile(context).parentFile?.mkdirs()
        pidFile(context).delete()
        process = pb.start()
        ServerService.start(context)
    }

    @Synchronized
    fun isAlive(): Boolean = process?.isAlive == true

    fun logFile(context: Context): File = File(context.filesDir, "logs/opencode-server.log")

    /** True once the HTTP port accepts a TCP connection. */
    fun portOpen(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", 4096), 300); true }
    } catch (_: Exception) {
        false
    }
}
