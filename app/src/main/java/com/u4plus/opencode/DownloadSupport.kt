package com.u4plus.opencode

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File

/** Helpers for the built-in downloader and hand-off to installed download managers. */
object DownloadSupport {
    data class ExternalDownloader(val packageName: String, val label: String)

    // Known package names of 1DM/1DM+ and ADM/ADM Pro. Installation is checked at runtime.
    private val KNOWN_DOWNLOADERS = listOf(
        "idm.internet.download.manager.plus",
        "idm.internet.download.manager",
        "idm.internet.download.manager.adm.lite",
        "com.dv.adm.pay",
        "com.dv.adm"
    )

    fun externalDownloaders(context: Context): List<ExternalDownloader> {
        val pm = context.packageManager
        val result = ArrayList<ExternalDownloader>()
        for (pkg in KNOWN_DOWNLOADERS) {
            try {
                val info = pm.getPackageInfo(pkg, 0)
                val label = pm.getApplicationLabel(info.applicationInfo).toString().ifBlank { pkg }
                result.add(ExternalDownloader(pkg, label))
            } catch (_: Exception) {
                // Not installed.
            }
        }
        return result
    }

    /** Hands the URL to an external downloader. Returns false when no activity handled it. */
    fun launchExternal(context: Context, pkg: String, url: String): Boolean {
        val pm = context.packageManager
        fun start(intent: Intent): Boolean {
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                if (intent.resolveActivity(pm) == null) return false
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            setPackage(pkg)
        }
        if (start(send)) return true
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage(pkg)
        }
        return start(view)
    }

    fun fileName(url: String, contentDisposition: String?, mimeType: String?): String {
        var name = parseContentDisposition(contentDisposition)
        if (name.isNullOrBlank()) {
            val raw = Uri.parse(url).lastPathSegment ?: ""
            name = Uri.decode(raw)
        }
        val cleaned = sanitize(name)
        if (cleaned.isNotEmpty()) {
            val ext = extensionForMime(mimeType)
            return if (ext != null && !cleaned.contains('.')) cleaned + ext else cleaned
        }
        return extensionForMime(mimeType)?.let { "download$it" } ?: "download"
    }

    private fun parseContentDisposition(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val extended = Regex("(?i)filename\\*\\s*=\\s*([^;]+)").find(value)
            ?.groupValues?.get(1)?.trim()?.trim('"')
        if (!extended.isNullOrBlank()) {
            val encoded = if (extended.contains("''")) extended.substringAfter("''") else extended
            return Uri.decode(encoded)
        }
        val quoted = Regex("(?i)filename\\s*=\\s*\"((?:\\\\.|[^\"])*)\"").find(value)
            ?.groupValues?.get(1)
        if (quoted != null) {
            return quoted.replace("\\\"", "\"").replace("\\\\", "\\")
        }
        return Regex("(?i)filename\\s*=\\s*([^;]+)").find(value)
            ?.groupValues?.get(1)?.trim()?.trim('"')
    }

    private fun sanitize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var name = raw.substringAfterLast('/').substringAfterLast('\\')
        name = name.replace(Regex("[\\u0000-\\u001f\\u007f]"), "")
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
            .trim('.')
        if (name.isEmpty() || name == "." || name == "..") return ""
        if (name.length > 180) {
            val dot = name.lastIndexOf('.')
            name = if (dot > 0 && name.length - dot <= 16) {
                name.take(180 - (name.length - dot)) + name.substring(dot)
            } else {
                name.take(180)
            }
        }
        return name
    }

    private fun extensionForMime(mime: String?): String? = when (mime?.lowercase()) {
        "application/vnd.android.package-archive" -> ".apk"
        "application/zip" -> ".zip"
        "application/gzip", "application/x-gzip" -> ".gz"
        "application/pdf" -> ".pdf"
        "application/octet-stream" -> ".bin"
        "text/plain" -> ".txt"
        else -> null
    }

    /** Picks a non-conflicting output path in the download directory. */
    fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists() && !File(dir, candidate.name + ".part").exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (true) {
            candidate = File(dir, "$base ($index)$ext")
            if (!candidate.exists() && !File(dir, candidate.name + ".part").exists()) return candidate
            index++
        }
    }
}
