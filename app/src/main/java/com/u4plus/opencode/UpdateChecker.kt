package com.u4plus.opencode

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks only the latest stable GitHub release for a newer APK of the same flavor.
 * Every request (API and APK download) goes through gh-proxy.org; there is no
 * direct-GitHub fallback. Downloads support resume/retry and verify the APK
 * SHA-256 marker from the release body, package name, version code and signing
 * certificate of the installed app.
 */
object UpdateChecker {
    private const val REPO = "U4PLUS/opencode-android"
    private const val API_URL = "https://gh-proxy.org/https://api.github.com/repos/$REPO/releases/latest"
    private const val PROXY = "https://gh-proxy.org/"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val directUrl: String,
        val sha256: String?
    )

    private class HttpStatusException(val code: Int, message: String) : IOException(message)

    fun fetch(): UpdateInfo {
        val json = JSONObject(readText(API_URL))
        if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) {
            throw IllegalStateException("latest release is not stable")
        }
        val body = json.optString("body")
        val m = Regex("(?m)^build:\\s*(\\d+)").find(body)
            ?: throw IllegalStateException("release body missing build number")
        val build = m.groupValues[1].toInt()

        // Prefer the release tag as the authoritative version name, falling back
        // to the body marker for older releases.
        val tagName = json.optString("tag_name").trim().trimStart('v', 'V').takeIf { it.isNotEmpty() }
        val bodyVersion = Regex("(?m)^version:\\s*([^\\s]+)").find(body)?.groupValues?.get(1)
        val versionName = tagName ?: bodyVersion ?: "build $build"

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

        val shaKey = if (BuildConfig.BUNDLED_OPENCODE) "sha256-full" else "sha256-lite"
        val sha = parseShaMarker(body, shaKey)
        return UpdateInfo(build, versionName, url, sha)
    }

    private fun parseShaMarker(body: String, key: String): String? {
        val line = Regex("(?im)^$key:\\s*(.+?)\\s*$").find(body) ?: return null
        val value = line.groupValues[1].trim()
        if (!Regex("[0-9a-fA-F]{64}").matches(value)) {
            throw IllegalStateException("release body has invalid $key marker")
        }
        return value.lowercase()
    }

    private fun readText(url: String): String {
        var lastError: Exception? = null
        for (attempt in 1..3) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("User-Agent", "opencode-android")
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                val code = conn.responseCode
                if (code !in 200..299) throw HttpStatusException(code, "HTTP $code")
                return conn.inputStream.bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                lastError = e
                if (e is HttpStatusException && e.code in 400..499 && e.code != 408 && e.code != 429) break
                if (attempt < 3) runCatching { Thread.sleep(700L * attempt) }
            } finally {
                conn?.disconnect()
            }
        }
        throw lastError ?: IOException("更新检查失败")
    }

    fun download(info: UpdateInfo, dest: File, progress: (Long, Long) -> Unit) {
        val sha = info.sha256
            ?: throw IllegalStateException("发布说明缺少 APK SHA-256，拒绝下载更新")
        HttpDownload.download(
            url = PROXY + info.directUrl,
            dest = dest,
            expectedSha256 = sha,
            maxRetries = 4,
            keepPartOnFailure = true,
            onProgress = progress
        )
    }

    fun isValidApk(
        context: Context,
        apk: File,
        expectedVersionCode: Int,
        expectedSha256: String? = null
    ): Boolean {
        if (!apk.isFile || apk.length() < 100_000L) return false
        return try {
            val shaOk = expectedSha256.isNullOrBlank() ||
                expectedSha256.equals(HttpDownload.sha256(apk), ignoreCase = true)
            if (!shaOk) {
                false
            } else {
                val pm = context.packageManager
                val info = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
                if (info == null) {
                    false
                } else {
                    val vc = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                    info.packageName == context.packageName &&
                        vc.toInt() == expectedVersionCode &&
                        sameSigner(context, info.signatures)
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun sameSigner(context: Context, archive: Array<Signature>?): Boolean {
        if (archive.isNullOrEmpty()) return false
        val installed = try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                .signatures
        } catch (_: Exception) {
            null
        }
        if (installed.isNullOrEmpty()) return false
        return digests(archive) == digests(installed)
    }

    private fun digests(signatures: Array<Signature>): Set<String> {
        val out = HashSet<String>()
        val md = MessageDigest.getInstance("SHA-256")
        for (sig in signatures) {
            md.reset()
            out.add(md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) })
        }
        return out
    }
}
