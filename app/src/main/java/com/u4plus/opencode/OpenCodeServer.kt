package com.u4plus.opencode

import android.content.Context
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/** Owns the single background `opencode serve` process running inside PRoot. */
object OpenCodeServer {
    private var process: Process? = null

    @Synchronized
    fun start(context: Context, password: String) {
        stop()
        val logDir = File(context.filesDir, "logs").apply { mkdirs() }
        val log = File(logDir, "opencode-server.log")
        val pb = ProcessBuilder(*ProotLauncher.serverArgs(context, password))
        val env = pb.environment()
        env.clear()
        ProotLauncher.env(context).forEach { entry ->
            val i = entry.indexOf('=')
            if (i > 0) env[entry.substring(0, i)] = entry.substring(i + 1)
        }
        pb.directory(File(context.filesDir, "rootfs"))
        pb.redirectErrorStream(true)
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        process = pb.start()
    }

    @Synchronized
    fun stop() {
        process?.let { p ->
            runCatching { p.destroy() }
            runCatching { p.waitFor() }
        }
        process = null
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
