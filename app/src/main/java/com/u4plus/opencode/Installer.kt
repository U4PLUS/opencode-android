package com.u4plus.opencode

import android.content.Context
import android.content.res.AssetManager
import android.net.ConnectivityManager
import android.os.Environment
import android.system.Os
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.GZIPInputStream

/**
 * First-run setup: PRoot bootstrap, Alpine rootfs and the opencode binary.
 * The password lives in SharedPreferences and can be changed from the settings page
 * (which restarts the service with the new password).
 */
object Installer {
    private const val PREFS = "opencode"
    private const val KEY_PASSWORD = "password"
    private const val KEY_WORK_DIR = "workspace_dir"
    private const val KEY_WORKSPACE_CHOSEN = "workspace_chosen"
    private const val MARKER = ".base-v1"
    private const val TUNA_BASE = "https://mirrors.tuna.tsinghua.edu.cn/alpine"
    private const val LINK_TARGET = "../../../root/.opencode/bin/opencode"
    const val OPENCODE_VERSION = "v2.6.7"
    const val OPENCODE_SHA256 = "5395ecbc685f6ead39d783c8fbb9cbdd0fbbd09b6435283e1ca7cb15f96074cc"
    const val OPENCODE_URL =
        "https://gh-proxy.org/https://github.com/anomalyco/opencode/releases/download/$OPENCODE_VERSION/opencode-linux-arm64-musl.tar.gz"

    fun password(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PASSWORD, null)?.takeIf { it.isNotEmpty() }

    fun setPassword(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_PASSWORD, value).commit()
    }

    fun binary(context: Context): File =
        File(context.filesDir, "rootfs/root/.opencode/bin/opencode")

    /** Default project directory mounted as /sdcard/opencode in the container. */
    fun workDir(context: Context): File {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_WORK_DIR, null)
        return if (saved.isNullOrBlank()) defaultWorkDir() else File(saved)
    }

    fun defaultWorkDir(): File = File(Environment.getExternalStorageDirectory(), "opencode")

    fun workDirChosen(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WORKSPACE_CHOSEN, false)

    /** Path shown to the user, using the familiar /sdcard prefix. */
    fun displayPath(file: File): String {
        val ext = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val path = file.absolutePath
        return when {
            path == ext -> "/sdcard"
            path.startsWith("$ext/") -> "/sdcard/" + path.substring(ext.length + 1)
            else -> path
        }
    }

    fun displayWorkDir(context: Context): String = displayPath(workDir(context))

    /**
     * Normalizes a user supplied workspace path. Only directories under the
     * primary external storage are accepted so PRoot can expose them as /sdcard.
     */
    fun normalizeWorkDir(raw: String): File {
        val ext = Environment.getExternalStorageDirectory().canonicalFile
        val text = raw.trim()
        if (text.isEmpty()) throw IllegalArgumentException("请输入工作区路径")
        var mapped = text
        when {
            mapped == "/sdcard" -> mapped = ext.absolutePath
            mapped.startsWith("/sdcard/") -> mapped = ext.absolutePath + mapped.substring(7)
            mapped == "/storage/emulated/0" -> mapped = ext.absolutePath
            mapped.startsWith("/storage/emulated/0/") ->
                mapped = ext.absolutePath + mapped.substring(19)
            !mapped.startsWith("/") -> mapped = ext.absolutePath + "/" + mapped
        }
        val candidate = File(mapped).canonicalFile
        val extPath = ext.path.trimEnd('/')
        if (candidate.path != extPath && !candidate.path.startsWith("$extPath/")) {
            throw IllegalArgumentException("工作区必须位于内部存储（/sdcard）下")
        }
        if (candidate.path == extPath) {
            throw IllegalArgumentException("请选择 /sdcard 下的子文件夹作为工作区")
        }
        return candidate
    }

    /** Selects the default workspace and marks the first-run choice as done. */
    fun useDefaultWorkDir(context: Context): Boolean {
        return runCatching {
            val dir = defaultWorkDir()
            if (!dir.isDirectory && !dir.mkdirs()) {
                false
            } else {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(KEY_WORK_DIR)
                    .putBoolean(KEY_WORKSPACE_CHOSEN, true)
                    .commit()
                dir.isDirectory
            }
        }.getOrDefault(false)
    }

    /** Saves a custom workspace after validating and creating it. */
    fun setWorkDir(context: Context, raw: String): File {
        val dir = normalizeWorkDir(raw)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IllegalArgumentException("无法创建目录：${displayPath(dir)}")
        }
        if (!dir.isDirectory) throw IllegalArgumentException("无法创建工作区目录")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WORK_DIR, dir.absolutePath)
            .putBoolean(KEY_WORKSPACE_CHOSEN, true)
            .commit()
        return dir
    }

    fun ensureWorkDir(context: Context): Boolean = runCatching {
        val dir = workDir(context)
        if (!dir.isDirectory) dir.mkdirs()
        dir.isDirectory
    }.getOrDefault(false)

    /** Work directory as seen inside PRoot (under the /sdcard bind mount). */
    fun containerWorkDir(context: Context): String? {
        if (!ensureWorkDir(context)) return null
        return runCatching {
            val ext = Environment.getExternalStorageDirectory().canonicalFile
            val dir = workDir(context).canonicalFile
            val extPath = ext.path.trimEnd('/')
            val path = dir.path
            when {
                path == extPath -> "/sdcard"
                path.startsWith("$extPath/") -> "/sdcard/" + path.substring(extPath.length + 1)
                else -> null
            }
        }.getOrNull()
    }

    /**
     * Exposes the binary on PATH inside the container: /usr/local/bin/opencode ->
     * ../../../root/.opencode/bin/opencode (relative link, so it follows the rootfs).
     */
    fun ensureBinaryLink(context: Context) {
        val rootfs = File(context.filesDir, "rootfs")
        if (!rootfs.isDirectory) return
        runCatching {
            val link = File(rootfs, "usr/local/bin/opencode")
            link.parentFile?.mkdirs()
            val existing = link.exists() || runCatching { Files.isSymbolicLink(link.toPath()) }.getOrDefault(false)
            if (existing) link.delete()
            Os.symlink(LINK_TARGET, link.absolutePath)
        }.onFailure { Logs.e(context, "install", "create opencode symlink failed", it) }
    }

    /** Version marker of the installed executable; bumping OPENCODE_VERSION reinstalls it. */
    fun binaryVersion(context: Context): String? =
        File(context.filesDir, "opencode.version").takeIf { it.exists() }?.readText()?.trim()
                ?.takeIf { it.isNotEmpty() }

    private fun markBinaryVersion(context: Context) {
        File(context.filesDir, "opencode.version").writeText(OPENCODE_VERSION)
    }

    fun isBaseReady(context: Context): Boolean =
        File(context.filesDir, MARKER).exists() &&
            File(context.filesDir, "usr/bin/proot").exists() &&
            File(context.filesDir, "rootfs/etc/alpine-release").exists() &&
            File(context.filesDir, "rootfs/usr/lib/libstdc++.so.6").exists() &&
            File(context.filesDir, "rootfs/usr/lib/libgcc_s.so.1").exists()

    fun installBase(context: Context, progress: (String) -> Unit) {
        val files = context.filesDir
        val usr = File(files, "usr")
        val rootfs = File(files, "rootfs")
        File(files, "tmp").mkdirs()
        File(files, "etc").mkdirs()
        if (!File(usr, "bin/proot").exists()) {
            progress("解压 PRoot 运行环境…")
            usr.mkdirs()
            unpack(context, listOf("bootstrap.tgz", "bootstrap.tar.gz", "bootstrap.tar"), usr)
        }
        val rootfsReady = File(rootfs, "etc/alpine-release").exists() &&
            File(rootfs, "usr/lib/libstdc++.so.6").exists() &&
            File(rootfs, "usr/lib/libgcc_s.so.1").exists()
        if (!rootfsReady) {
            progress("解压 Alpine rootfs…")
            rootfs.mkdirs()
            unpack(context, listOf("alpine.tgz", "alpine.tar.gz", "alpine.tar"), rootfs)
        }
        configure(context)
        File(files, MARKER).writeText("ok")
    }

    fun configure(context: Context) {
        val rootfs = File(context.filesDir, "rootfs")
        if (!rootfs.isDirectory) return
        File(rootfs, "sdcard").mkdirs()
        File(rootfs, "storage/emulated/0").mkdirs()
        val release = File(rootfs, "etc/alpine-release")
        if (!release.exists()) return
        val version = release.readText().trim().split('.').take(2).joinToString(".")
        if (version.isEmpty()) return
        File(rootfs, "etc/apk/repositories").writeText(
            "$TUNA_BASE/v$version/main\n$TUNA_BASE/v$version/community\n"
        )
        writeResolvConf(context)
        ensureWorkDir(context)
        ensureBinaryLink(context)
    }

    /** Unpacks the bundled opencode archive (full flavor). */
    fun installBundledBinary(context: Context, progress: (String) -> Unit) {
        progress("解压内置的 OpenCode…")
        val dir = File(context.filesDir, "rootfs/root/.opencode/bin").apply { mkdirs() }
        unpack(context, listOf("opencode.tgz", "opencode.tar.gz", "opencode.tar"), dir)
        val exe = findBinary(dir) ?: throw IllegalStateException("opencode binary missing")
        if (exe != binary(context)) {
            exe.copyTo(binary(context), overwrite = true)
        }
        binary(context).setExecutable(true, false)
        ensureBinaryLink(context)
        markBinaryVersion(context)
    }

    /** Unpacks a downloaded opencode archive. */
    fun extractBinary(context: Context, archive: File, progress: (String) -> Unit) {
        progress("解压 OpenCode…")
        val dir = File(context.filesDir, "rootfs/root/.opencode/bin").apply { mkdirs() }
        archive.inputStream().use { raw ->
            val input = if (archive.name.endsWith(".gz")) GZIPInputStream(raw, 64 * 1024) else raw
            TarGzExtractor.extract(input, dir)
        }
        val exe = findBinary(dir) ?: throw IllegalStateException("opencode binary missing")
        if (exe != binary(context)) exe.copyTo(binary(context), overwrite = true)
        binary(context).setExecutable(true, false)
        ensureBinaryLink(context)
        markBinaryVersion(context)
    }

    private fun findBinary(dir: File): File? {
        val direct = File(dir, "opencode")
        if (direct.isFile) return direct
        return dir.walkTopDown().firstOrNull { it.isFile && it.name == "opencode" }
    }

    /** Stops the server and wipes the container; the password is kept. */
    fun resetContainer(context: Context) {
        OpenCodeServer.stop(context)
        ServerService.stop(context)
        val files = context.filesDir
        File(files, MARKER).delete()
        File(files, "rootfs").deleteRecursively()
        File(files, "usr").deleteRecursively()
        File(files, "tmp").deleteRecursively()
        File(files, "tmp-server").deleteRecursively()
        File(files, "cache").deleteRecursively()
        File(files, "logs/opencode-server.log").delete()
        File(files, "opencode.version").delete()
    }

    private fun unpack(context: Context, names: List<String>, dest: File) {
        openAny(context, names).use { input -> TarGzExtractor.extract(input, dest) }
    }

    private fun openAny(context: Context, names: List<String>): InputStream {
        val assets = context.assets
        val available = assets.list("")?.toSet() ?: emptySet()
        val name = names.firstOrNull { it in available }
            ?: throw IllegalStateException("missing asset: ${names.joinToString()}")
        val buffered = BufferedInputStream(assets.open(name, AssetManager.ACCESS_STREAMING), 64 * 1024)
        buffered.mark(2)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        return if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(buffered, 64 * 1024) else buffered
    }

    private fun writeResolvConf(context: Context) {
        val servers = LinkedHashSet<String>()
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.forEach { addr ->
                val ip = addr.hostAddress ?: return@forEach
                if (!ip.contains(':')) servers.add(ip)
            }
        } catch (_: Exception) {}
        if (servers.isEmpty()) {
            servers.add("1.1.1.1")
            servers.add("8.8.8.8")
        }
        val text = servers.joinToString("\n") { "nameserver $it" } + "\n"
        File(context.filesDir, "etc/resolv.conf").let {
            it.parentFile?.mkdirs()
            it.writeText(text)
        }
    }
}
