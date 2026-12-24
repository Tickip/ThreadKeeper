package com.tickip.threadkeeper

import android.content.Context
import java.net.URI

/** Server address, public share address, the last page shown (so a cold start reopens where you were) and the update check. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("threadkeeper", Context.MODE_PRIVATE)

    /**
     * The site the app shows; null until one is entered, and the app then opens
     * the settings screen. Versions before 0.2.1 had a built-in address and saved
     * no server, only the last page; that page's origin is taken over once, so
     * those installs are not asked again.
     */
    var serverUrl: String?
        get() {
            sp.getString("server_url", null)?.let { return it }
            val migrated = serverFromLastPage(sp.getString("last_url", null)) ?: return null
            sp.edit().putString("server_url", migrated).apply()
            return migrated
        }
        set(value) = sp.edit().putString("server_url", value).remove("last_url").apply()

    /** Where shared links point, so people you share with don't get a home-network address. */
    var shareBase: String
        get() = sp.getString("share_base", null)
            ?.takeUnless { it == OLD_DEFAULT_SHARE_BASE } ?: DEFAULT_SHARE_BASE
        set(value) = sp.edit().putString("share_base", value).apply()

    var lastUrl: String?
        get() = sp.getString("last_url", null)
        set(value) = sp.edit().putString("last_url", value).apply()

    /** Pages with a saved copy on this phone; see [SavedPages]. */
    var savedPages: String?
        get() = sp.getString("saved_pages", null)
        set(value) = sp.edit().putString("saved_pages", value).apply()

    /** The reader's own list; see [ReadLater]. */
    var readLater: String?
        get() = sp.getString("read_later", null)
        set(value) = sp.edit().putString("read_later", value).apply()

    /** When the app last asked GitHub for a newer version (ms since epoch; 0 = never). */
    var lastUpdateCheck: Long
        get() = sp.getLong("update_checked_at", 0L)
        set(value) = sp.edit().putLong("update_checked_at", value).apply()

    /** The newest version seen on GitHub, kept so the bar can show between checks. */
    var availableVersionCode: Int
        get() = sp.getInt("update_code", 0)
        set(value) = sp.edit().putInt("update_code", value).apply()

    var availableVersionName: String?
        get() = sp.getString("update_name", null)
        set(value) = sp.edit().putString("update_name", value).apply()

    /** The version whose bar was dismissed; it stays hidden until a newer one is posted. */
    var dismissedVersionCode: Int
        get() = sp.getInt("update_dismissed", 0)
        set(value) = sp.edit().putInt("update_dismissed", value).apply()

    companion object {
        const val DEFAULT_SHARE_BASE = "https://threadkeeper.org/"
        /** The default before 0.2.4; saving Settings stored it, so treat it as "not set". */
        const val OLD_DEFAULT_SHARE_BASE = "https://threadkeeper" + ".com/"

        /** "192.0.2.10:8765" → "http://192.0.2.10:8765/"; returns null when it is not a usable URL. */
        fun normalize(input: String): String? {
            var s = input.trim()
            if (s.isEmpty()) return null
            if (!s.contains("://")) s = "http://$s"
            val uri = parse(s) ?: return null
            if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrEmpty()) return null
            if (uri.rawPath.isNullOrEmpty()) {
                // Put the "/" before any query or fragment.
                val cut = s.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) s.length else it }
                s = s.substring(0, cut) + "/" + s.substring(cut)
            }
            return s
        }

        /**
         * The server address for an install that saved only a last page:
         * "http://192.0.2.10:8765/threads/4" → "http://192.0.2.10:8765/".
         * Keeps a port only when it is not the scheme's default.
         */
        fun serverFromLastPage(lastUrl: String?): String? {
            if (origin(lastUrl) == null) return null
            val uri = parse(lastUrl!!) ?: return null
            val scheme = uri.scheme.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val defaultPort = if (scheme == "https") 443 else 80
            val port = if (uri.port == -1 || uri.port == defaultPort) "" else ":${uri.port}"
            return "$scheme://${uri.host.lowercase()}$port/"
        }

        /** A page of the site by its [path], such as "/threads.html". */
        fun page(server: String, path: String): String? =
            if (origin(server) == null) null else parse(server)?.resolve(path)?.toString()

        /** scheme://host:port, used to decide what stays inside the app. */
        fun origin(url: String?): String? {
            if (url == null) return null
            val uri = parse(url) ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host ?: return null
            val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
            return "$scheme://$host:$port".lowercase()
        }

        /**
         * The link to share for [pageUrl]: a page on [server] gets the origin of
         * [shareBase] instead, keeping its path, query and fragment. Any other
         * address is shared as it is.
         */
        fun shareUrl(pageUrl: String, server: String?, shareBase: String?): String {
            if (origin(pageUrl) == null || origin(pageUrl) != origin(server)) return pageUrl
            val base = shareBase?.let { normalize(it) }?.let { parse(it) } ?: return pageUrl
            val page = parse(pageUrl) ?: return pageUrl
            val scheme = base.scheme.lowercase()
            val defaultPort = if (scheme == "https") 443 else 80
            val port = if (base.port == -1 || base.port == defaultPort) "" else ":${base.port}"
            val sb = StringBuilder("$scheme://${base.host.lowercase()}$port")
            sb.append(page.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            page.rawQuery?.let { sb.append('?').append(it) }
            page.rawFragment?.let { sb.append('#').append(it) }
            return sb.toString()
        }

        private fun parse(s: String): URI? = try { URI(s) } catch (_: Exception) { null }
    }
}
