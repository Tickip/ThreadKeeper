package com.tickip.threadkeeper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPagesTest {
    private val base = "http://192.0.2.10:8765"

    @Test fun findsASavedPageAndKeepsThePlaceOnIt() {
        val text = SavedPages.record(null, "$base/story.html?key=a#dev-1", 5)
        val hit = SavedPages.find(text, "$base/story.html?key=a#dev-2")!!
        assertEquals("$base/story.html?key=a#dev-2", hit.url)
        assertEquals(5L, hit.time)
    }

    @Test fun anotherStoryIsNotSaved() {
        val text = SavedPages.record(null, "$base/story.html?key=a", 5)
        assertNull(SavedPages.find(text, "$base/story.html?key=b"))
        assertNull(SavedPages.find(null, "$base/"))
        assertNull(SavedPages.find("", "$base/"))
    }

    @Test fun aFilteredListFallsBackToThePlainList() {
        val text = SavedPages.record(null, "$base/threads.html", 7)
        assertEquals("$base/threads.html", SavedPages.find(text, "$base/threads.html?state=open")!!.url)
        assertFalse(SavedPages.has(text, "$base/threads.html?state=open"))
        assertTrue(SavedPages.has(text, "$base/threads.html#top"))
    }

    @Test fun openingAgainMovesTheTime() {
        val text = SavedPages.record(SavedPages.record(null, "$base/", 1), "$base/", 9)
        assertEquals("9 $base/", text)
    }

    @Test fun theOldestDropOff() {
        var text: String? = null
        for (i in 0..SavedPages.MAX) text = SavedPages.record(text, "$base/$i", i.toLong())
        assertNull(SavedPages.find(text, "$base/0"))
        assertEquals(1L, SavedPages.find(text, "$base/1")!!.time)
    }

    @Test fun badLinesAreSkipped() {
        assertEquals(3L, SavedPages.find("junk\n\nx y\n3 $base/", "$base/")!!.time)
    }

    @Test fun shortcutPages() {
        assertEquals("$base/threads.html", Prefs.page("$base/", "/threads.html"))
        assertEquals("$base/search.html", Prefs.page("$base/some/page?x=1", "/search.html"))
        assertNull(Prefs.page("not an address", "/threads.html"))
    }
}
