package com.tickip.threadkeeper

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The app's own copies of the site's files (pages, data, scripts, pictures),
 * used while the server can't be reached. Android's WebView keeps a cache too,
 * but may drop anything from it at any time, so saved pages can't count on it.
 *
 * Each address is one file: a few header lines, an empty line, then the content.
 */
class PageStore(private val dir: File, private val maxBytes: Long = 80L * 1024 * 1024) {
    class Copy(val type: String, val charset: String?, val content: InputStream)

    companion object {
        /** Bigger files are left to the WebView's own cache. */
        private const val MAX_FILE = 8 * 1024 * 1024
        private const val TIMEOUT_MS = 10_000
        private const val FRONT_PICTURES = 16

        /** The scripts, styles and first pictures a page's HTML names, as full addresses. */
        fun parts(pageUrl: String, html: String): List<String> {
            val files = Regex("""(?:src|href)="(/[^"/][^"]*\.(?:js|css|svg)(?:\?[^"]*)?)"""").findAll(html).map { it.groupValues[1] }
            val pictures = Regex(""""(/art/[^"\\\s]+)"""").findAll(html).map { it.groupValues[1] }.distinct().take(FRONT_PICTURES)
            return (files + pictures).distinct().mapNotNull {
                try { URL(URL(pageUrl), it).toString() } catch (_: Exception) { null }
            }.toList()
        }
    }

    private fun file(url: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(url.substringBefore('#').toByteArray())
        return File(dir, hash.joinToString("") { "%02x".format(it) })
    }

    /** When the copy of [url] was last checked against the server; 0 = there is none. */
    fun time(url: String): Long = file(url).lastModified()

    fun open(url: String): Copy? {
        val input = try { file(url).inputStream().buffered() } catch (_: Exception) { return null }
        return try {
            val head = readHead(input)
            val type = head["type"] ?: "application/octet-stream"
            val charset = type.substringAfter("charset=", "").substringBefore(';').trim(' ', '"')
            Copy(type.substringBefore(';').trim(), charset.ifEmpty { null }, input)
        } catch (_: Exception) {
            input.close()
            null
        }
    }

    private fun readHead(input: InputStream): Map<String, String> {
        val head = HashMap<String, String>()
        while (true) {
            val line = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) throw java.io.EOFException()
                if (c == '\n'.code) break
                line.append(c.toChar())
            }
            if (line.isEmpty()) return head
            head[line.substring(0, line.indexOf("="))] = line.substring(line.indexOf("=") + 1)
        }
    }

    /**
     * Fetch [url] and keep it; an unchanged file is not downloaded again. A copy
     * that is already there stays when the server fails. Call off the main thread.
     */
    fun save(url: String): Boolean {
        val target = file(url)
        val etag = try { target.inputStream().buffered().use { readHead(it)["etag"] } } catch (_: Exception) { null }
        var conn: HttpURLConnection? = null
        var part: File? = null
        try {
            conn = URL(url.substringBefore('#')).openConnection() as HttpURLConnection
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            if (!etag.isNullOrEmpty()) conn.setRequestProperty("If-None-Match", etag)
            if (conn.responseCode == 304) return target.setLastModified(System.currentTimeMillis())
            // Gone from the site: don't keep showing it.
            if (conn.responseCode == 404 || conn.responseCode == 410) target.delete()
            if (conn.responseCode != 200) return false
            dir.mkdirs()
            val temp = File.createTempFile("new", ".part", dir).also { part = it }
            temp.outputStream().buffered().use { out ->
                out.write("type=${conn.contentType.orEmpty()}\netag=${conn.getHeaderField("ETag").orEmpty()}\n\n".toByteArray(Charsets.ISO_8859_1))
                var total = 0
                val buffer = ByteArray(16 * 1024)
                conn.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE) return false
                        out.write(buffer, 0, n)
                    }
                }
            }
            return temp.renameTo(target)
        } catch (_: Exception) {
            return false
        } finally {
            part?.delete()
            conn?.disconnect()
        }
    }

    /** Drop the copies not seen for longest until everything fits, but never those of [keep]. */
    fun trim(keep: Collection<String> = emptyList()) {
        val kept = keep.mapTo(HashSet()) { file(it).name }
        val files = dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        var total = 0L
        for (f in files) {
            total += f.length()
            if (total > maxBytes && f.name !in kept) f.delete()
        }
    }
}
