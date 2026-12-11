package com.tickip.threadkeeper

import java.net.HttpURLConnection
import java.net.URL

/**
 * Looks for a newer build on the android-latest GitHub release.
 *
 * The parsing and comparison below are plain functions so they can be tested
 * on the JVM; [fetch] does the network call and must run off the main thread.
 */
object UpdateCheck {
    const val VERSION_URL = "https://github.com/Tickip/ThreadKeeper/releases/download/android-latest/version.json"
    const val APK_URL = "https://github.com/Tickip/ThreadKeeper/releases/download/android-latest/threadkeeper-android.apk"

    /** Check at most this often. */
    const val INTERVAL_MS = 6L * 60 * 60 * 1000

    private const val TIMEOUT_MS = 5000
    private const val MAX_REDIRECTS = 5
    private const val MAX_BYTES = 16 * 1024

    data class Remote(val versionCode: Int, val versionName: String)

    /** Reads `{"versionCode": N, "versionName": "x.y.z"}`; null when either field is missing or malformed. */
    fun parse(json: String?): Remote? {
        if (json == null) return null
        val code = Regex(""""versionCode"\s*:\s*(\d{1,9})(?![\d.])""").find(json)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        val name = Regex(""""versionName"\s*:\s*"([^"\\]{1,40})"""").find(json)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: return null
        if (code <= 0) return null
        return Remote(code, name)
    }

    /** True when it is time to ask again ([lastCheck] 0 = never; a clock that went backwards also counts). */
    fun isDue(now: Long, lastCheck: Long): Boolean =
        lastCheck <= 0 || now < lastCheck || now - lastCheck >= INTERVAL_MS

    /** Show the bar for [remoteCode] if it is newer than this build and newer than the one last dismissed. */
    fun shouldShow(remoteCode: Int, currentCode: Int, dismissedCode: Int): Boolean =
        remoteCode > currentCode && remoteCode > dismissedCode

    /** Downloads and parses version.json; null on any failure. Blocking. */
    fun fetch(): Remote? = try {
        parse(download(VERSION_URL))
    } catch (_: Exception) {
        null
    }

    /** GET with redirects followed by hand: GitHub sends release assets to another host. */
    private fun download(start: String): String? {
        var url = URL(start)
        repeat(MAX_REDIRECTS + 1) {
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.useCaches = false
                conn.setRequestProperty("Accept", "application/json, application/octet-stream")
                conn.setRequestProperty("User-Agent", "ThreadkeeperApp/${BuildConfig.VERSION_NAME}")
                when (conn.responseCode) {
                    in 300..399 -> {
                        val next = conn.getHeaderField("Location") ?: return null
                        val resolved = URL(url, next)
                        if (resolved.protocol != "https") return null
                        url = resolved
                    }
                    200 -> {
                        val bytes = conn.inputStream.use { input ->
                            val buf = java.io.ByteArrayOutputStream()
                            val chunk = ByteArray(4096)
                            while (true) {
                                val n = input.read(chunk)
                                if (n < 0) break
                                buf.write(chunk, 0, n)
                                if (buf.size() > MAX_BYTES) return null
                            }
                            buf.toByteArray()
                        }
                        return String(bytes, Charsets.UTF_8)
                    }
                    else -> return null
                }
            } finally {
                conn.disconnect()
            }
        }
        return null
    }
}
