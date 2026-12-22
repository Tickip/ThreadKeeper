package com.tickip.threadkeeper

/**
 * Which pages were opened while the server answered, and when. The pages
 * themselves are in the WebView's own cache; this list only says that a copy
 * should be there and how old it is. Kept as one "time address" line per page,
 * oldest first.
 */
object SavedPages {
    const val MAX = 300

    class Hit(val url: String, val time: Long)

    /** The part after # is a place on the page, not another page. */
    fun key(url: String): String = url.substringBefore('#')

    private fun parse(text: String?): LinkedHashMap<String, Long> {
        val pages = LinkedHashMap<String, Long>()
        text?.lineSequence()?.forEach { line ->
            val time = line.substringBefore(' ').toLongOrNull()
            val url = line.substringAfter(' ', "")
            if (time != null && url.isNotEmpty()) pages[url] = time
        }
        return pages
    }

    /** [text] with [url] saved at [now]; the oldest pages drop off after [MAX]. */
    fun record(text: String?, url: String, now: Long): String {
        val key = key(url)
        if (key.isEmpty() || key.any { it.isWhitespace() }) return text.orEmpty()
        val pages = parse(text)
        pages.remove(key)
        pages[key] = now
        return pages.entries.toList().takeLast(MAX).joinToString("\n") { "${it.value} ${it.key}" }
    }

    /** Whether [url] itself has a saved copy, not just the plain list behind it. */
    fun has(text: String?, url: String): Boolean = key(url) in parse(text)

    /**
     * The saved copy to show for [url]. The site's lists change the part after ?
     * while you filter them, without loading a page, so the plain list counts too.
     */
    fun find(text: String?, url: String): Hit? {
        val pages = parse(text)
        val key = key(url)
        pages[key]?.let { return Hit(url, it) }
        val plain = key.substringBefore('?')
        return pages[plain]?.let { Hit(plain, it) }
    }
}
