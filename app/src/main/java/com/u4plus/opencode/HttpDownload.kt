package com.u4plus.opencode

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Small resumable HTTP downloader used for OpenCode binaries, app updates and
 * in-app browser downloads. It supports Range resume, retries and optional
 * SHA-256 verification. Callers that want to resume after a process restart
 * keep the `.part` file; browser downloads delete it on failure.
 */
object HttpDownload {
    private const val CONNECT_TIMEOUT = 20_000
    private const val READ_TIMEOUT = 60_000
    private const val MAX_REDIRECTS = 6
    private const val BUFFER_SIZE = 128 * 1024

    private class FatalHttpException(message: String) : IOException(message)

    fun download(
        url: String,
        dest: File,
        expectedSha256: String? = null,
        maxRetries: Int = 3,
        keepPartOnFailure: Boolean = true,
        userAgent: String? = null,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }
    ): File {
        val parent = dest.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
            throw IOException("无法创建目录：${parent.absolutePath}")
        }
        val part = File(parent, dest.name + ".part")
        var lastError: Exception? = null
        val attempts = maxRetries.coerceAtLeast(1)
        for (attempt in 1..attempts) {
            try {
                downloadAttempt(url, part, userAgent, onProgress)
                if (!expectedSha256.isNullOrBlank()) {
                    val actual = sha256(part)
                    if (!expectedSha256.equals(actual, ignoreCase = true)) {
                        part.delete()
                        throw IOException("文件校验失败（SHA-256 不匹配）")
                    }
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    try {
                        part.copyTo(dest, overwrite = true)
                        part.delete()
                    } catch (e: Exception) {
                        dest.delete()
                        throw e
                    }
                }
                return dest
            } catch (e: InterruptedException) {
                if (!keepPartOnFailure) part.delete()
                throw e
            } catch (e: Exception) {
                lastError = e
                if (!keepPartOnFailure) part.delete()
                if (e is FatalHttpException) throw e
                if (attempt < attempts) {
                    try {
                        Thread.sleep(700L * attempt)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        if (!keepPartOnFailure) part.delete()
                        throw ie
                    }
                }
            }
        }
        throw lastError ?: IOException("下载失败")
    }

    private fun downloadAttempt(
        url: String,
        part: File,
        userAgent: String?,
        onProgress: (Long, Long) -> Unit
    ) {
        var existing = if (part.isFile) part.length() else 0L
        var currentUrl = url
        var redirects = 0
        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: "opencode-android")
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Accept-Encoding", "identity")
                if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
            }
            try {
                conn.connect()
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw FatalHttpException("HTTP $code 缺少重定向地址")
                    if (++redirects > MAX_REDIRECTS) throw FatalHttpException("重定向次数过多")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code == 416) {
                    part.delete()
                    existing = 0L
                    throw IOException("HTTP 416（已清理断点，将重新下载）")
                }
                if (code !in 200..299) {
                    val msg = "HTTP $code"
                    if (code in 400..499 && code != 408 && code != 429) throw FatalHttpException(msg)
                    throw IOException(msg)
                }

                val total: Long
                val append: Boolean
                if (existing > 0L && code == 206) {
                    val range = conn.getHeaderField("Content-Range")
                    val m = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)").find(range ?: "")
                    val start = m?.groupValues?.getOrNull(1)?.toLongOrNull()
                    if (start == null || start != existing) {
                        part.delete()
                        existing = 0L
                        throw IOException("服务器返回了无效的断点范围")
                    }
                    total = m.groupValues.getOrNull(3)?.toLongOrNull() ?: 0L
                    append = true
                } else {
                    // Server ignored Range (200) or fresh download: start from zero.
                    existing = 0L
                    total = conn.contentLengthLong.takeIf { it > 0L } ?: 0L
                    append = false
                }

                var done = if (append) existing else 0L
                conn.inputStream.use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buf = ByteArray(BUFFER_SIZE)
                        var lastReport = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 250L) {
                                lastReport = now
                                onProgress(done, total)
                            }
                        }
                    }
                }
                if (total > 0L && done != total) {
                    throw IOException("连接中断（已下载 $done / $total 字节），可重试续传")
                }
                onProgress(done, if (total > 0L) total else done)
                return
            } finally {
                conn.disconnect()
            }
        }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER_SIZE)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
