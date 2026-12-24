package com.tickip.threadkeeper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadLaterTest {
    private val base = "http://192.0.2.10:8765"
    private val thread = "$base/thread.html?id=ep-1"
    private val story = "$base/story.html?key=a"

    @Test fun onlyThingsToReadCanBeAdded() {
        assertTrue(ReadLater.canAdd(thread))
        assertTrue(ReadLater.canAdd("$story#dev-2"))
        for (no in listOf(null, "$base/", "$base/threads.html?state=open", "$base/search.html?q=x", "$base/thread.html", "a b"))
            assertFalse("$no", ReadLater.canAdd(no))
    }

    @Test fun newestFirstAndOncePerPage() {
        var text = ReadLater.add(null, thread, "The 2026 midterms — Threadkeeper", 1)
        text = ReadLater.add(text, story, "Tab\tand\nline", 2)
        text = ReadLater.add(text, "$thread#top", "Midterms", 3)
        assertEquals(listOf(thread, story), ReadLater.items(text).map { it.url })
        assertEquals(listOf("Midterms", "Tab and line"), ReadLater.items(text).map { it.title })
        assertTrue(ReadLater.has(text, "$story#x"))
        assertFalse(ReadLater.has(ReadLater.remove(text, "$story#x"), story))
    }

    @Test fun titles() {
        assertEquals("The 2026 midterms", ReadLater.cleanTitle("The 2026 midterms — Threadkeeper", thread))
        assertEquals(thread, ReadLater.cleanTitle(null, thread))
    }

    @Test fun updateKeepsPlaceAndTitleAndIgnoresPagesNotListed() {
        var text = ReadLater.add(ReadLater.add(null, thread, "T", 1), story, "S", 2)
        text = ReadLater.update(text, thread, null, listOf(thread, "$base/app.js", "$base/bad one"))
        val item = ReadLater.items(text)[1]
        assertEquals("T", item.title); assertEquals(1L, item.added)
        assertEquals(listOf(thread, "$base/app.js"), item.files)
        assertEquals(text, ReadLater.update(text, "$base/story.html?key=z", "Z", emptyList()))
    }

    @Test fun badLinesAreSkipped() {
        assertEquals(0, ReadLater.items("").size)
        assertEquals(1, ReadLater.items("junk\n\nx\ty\tz\n5\t$thread\tT").size)
    }
}
