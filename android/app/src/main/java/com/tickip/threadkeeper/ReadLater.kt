package com.tickip.threadkeeper

import java.net.URI

/**
 * The reader's own "Read later" list, kept only on this phone. One line per
 * page, newest first: when it was added, address, title, then the files the
 * page needs to open without the server, separated by tabs.
 */
object ReadLater {
    const val MAX = 100

    /** The site's pages that are something to read, not a list or a search. */
    private val READABLE = setOf("/thread.html", "/story.html", "/development.html", "/article.html")

    class Item(val url: String, val title: String, val added: Long, val files: List<String>)

    fun canAdd(url: String?): Boolean {
        val uri = try { URI(url ?: return false) } catch (_: Exception) { return false }
        return uri.path in READABLE && !uri.rawQuery.isNullOrEmpty()
    }

    /** The page's name without the site's: "The 2026 midterms — Threadkeeper". */
    fun cleanTitle(title: String?, url: String): String =
        title.orEmpty().replace(Regex("\\s+"), " ").removeSuffix(" — Threadkeeper").trim().ifEmpty { url }

    fun items(text: String?): List<Item> = text.orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split('\t')
        val added = parts[0].toLongOrNull()
        if (added == null || parts.size < 3 || parts[1].isEmpty()) null else Item(parts[1], parts[2], added, parts.drop(3))
    }.toList()

    private fun write(items: List<Item>): String =
        items.joinToString("\n") { (listOf(it.added.toString(), it.url, it.title) + it.files).joinToString("\t") }

    fun has(text: String?, url: String?): Boolean =
        url != null && items(text).any { it.url == SavedPages.key(url) }

    fun add(text: String?, url: String, title: String?, now: Long): String {
        val key = SavedPages.key(url)
        return write(listOf(Item(key, cleanTitle(title, key), now, listOf(key))) + items(text).filter { it.url != key })
    }

    fun remove(text: String?, url: String): String =
        write(items(text).filter { it.url != SavedPages.key(url) })

    /** A newer title or file list for a page already on the list; otherwise nothing changes. */
    fun update(text: String?, url: String, title: String?, files: List<String>): String {
        val key = SavedPages.key(url)
        return write(items(text).map {
            if (it.url != key) it
            else Item(key, if (title.isNullOrBlank()) it.title else cleanTitle(title, key), it.added,
                      (listOf(key) + files.filter { f -> f.none { c -> c.isWhitespace() } }).distinct())
        })
    }
}
