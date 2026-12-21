package com.u4plus.opencode

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Checks the `nightly` GitHub release for a newer APK of the same flavor. */
object UpdateChecker {
    private const val REPO = "U4PLUS/opencode-android"
    private const val API_PATH = "https://api.github.com/repos/$REPO/releases/tags/nightly"
    private const val PROXY = "https://gh-proxy.org/"

    data class UpdateInfo(val versionCode: Int, val versionName: String, val directUrl: String)

    fun fetch(): UpdateInfo {
        var last: Exception? = null
        for (api in listOf(API_PATH, PROXY + API_PATH)) {
            try {
                val json = JSONObject(readText(api))
                val body = json.optString("body")
                val m = Regex("(?m)^build:\\s*(\\d+)").find(body)
                    ?: throw IllegalStateException("release body missing build number")
                val build = m.groupValues[1].toInt()
                val vm = Regex("(?m)^version:\\s*([^\\s]+)").find(body)
                val versionName = vm?.groupValues?.get(1) ?: "build $build"
                val want =
                    if (BuildConfig.BUNDLED_OPENCODE) "opencode-android-full.apk" else "opencode-android.apk"
                val assets = json.optJSONArray("assets")
                    ?: throw IllegalStateException("release has no assets")
                var url: String? = null
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name") == want) {
                        url = a.optString("browser_download_url")
                        break
                    }
                }
                if (url.isNullOrEmpty()) throw IllegalStateException("release asset missing: $want")
                return UpdateInfo(build, versionName, url)
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("update check failed")
    }

    private fun readText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", "opencode-android")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun download(info: UpdateInfo, dest: File, progress: (Long, Long) -> Unit) {
        var last: Exception? = null
        for (url in listOf(PROXY + info.directUrl, info.directUrl)) {
            val tmp = File(dest.parentFile, dest.name + ".part")
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = true
                conn.connect()
                if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(128 * 1024)
                        var done = 0L
                        var lastReport = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 300) {
                                lastReport = now
                                progress(done, total)
                            }
                        }
                    }
                }
                progress(total, total)
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, true)
                    tmp.delete()
                }
                return
            } catch (e: Exception) {
                last = e
                tmp.delete()
            }
        }
        throw last ?: IllegalStateException("download failed")
    }

    fun isValidApk(context: Context, apk: File, expectedVersionCode: Int): Boolean {
        if (!apk.isFile || apk.length() < 100_000L) return false
        return try {
            val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0) ?: return false
            val vc = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            info.packageName == context.packageName && vc.toInt() == expectedVersionCode
        } catch (_: Exception) {
            false
        }
    }
}
