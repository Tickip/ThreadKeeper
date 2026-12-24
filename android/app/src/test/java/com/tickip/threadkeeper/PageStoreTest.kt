package com.tickip.threadkeeper

import java.net.ServerSocket
import java.nio.file.Files
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageStoreTest {
    private val dir = Files.createTempDirectory("pages").toFile()
    private val socket = ServerSocket(0)
    private val base = "http://127.0.0.1:${socket.localPort}"
    @Volatile private var body = "<p>héllo</p>"
    @Volatile private var status = "200 OK"
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())

    init {
        thread(isDaemon = true) {
            while (true) {
                val s = try { socket.accept() } catch (_: Exception) { break }
                s.use {
                    val lines = it.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { l -> l.isNotEmpty() }.toList() }
                    asked += lines.joinToString("\n")
                    val same = lines.any { l -> l.equals("If-None-Match: \"${body.hashCode()}\"", ignoreCase = true) }
                    val bytes = if (same) ByteArray(0) else body.toByteArray()
                    val line = if (same) "304 Not Modified" else status
                    it.getOutputStream().write(("HTTP/1.0 $line\r\nContent-Type: text/html; charset=utf-8\r\nETag: \"${body.hashCode()}\"\r\nContent-Length: ${bytes.size}\r\n\r\n").toByteArray() + bytes)
                }
            }
        }
    }

    @After fun close() { socket.close(); dir.deleteRecursively() }

    private fun PageStore.text(url: String) = open(url)?.content?.use { it.readBytes().toString(Charsets.UTF_8) }

    @Test fun savesAndReadsBack() {
        val store = PageStore(dir)
        assertTrue(store.save("$base/#top"))
        val copy = store.open("$base/")!!
        assertEquals("text/html", copy.type)
        assertEquals("utf-8", copy.charset)
        assertEquals("<p>héllo</p>", copy.content.use { it.readBytes().toString(Charsets.UTF_8) })
        assertNull(store.open("$base/other"))
        assertEquals(0L, store.time("$base/other"))
    }

    @Test fun unchangedIsNotDownloadedAgainAndChangedIs() {
        val store = PageStore(dir)
        store.save("$base/")
        assertTrue(store.save("$base/"))
        assertTrue(asked[1].contains("If-None-Match", ignoreCase = true))
        assertEquals("<p>héllo</p>", store.text("$base/"))
        body = "new"
        assertTrue(store.save("$base/"))
        assertEquals("new", store.text("$base/"))
    }

    @Test fun aFailingServerKeepsTheCopy() {
        val store = PageStore(dir)
        store.save("$base/")
        body = "busy"; status = "503 Busy"
        assertFalse(store.save("$base/"))
        socket.close()
        assertFalse(store.save("$base/"))
        assertEquals("<p>héllo</p>", store.text("$base/"))
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun theOldestGoFirst() {
        val store = PageStore(dir, maxBytes = 150)
        store.save("$base/old"); dir.listFiles()!!.forEach { it.setLastModified(1000) }
        store.save("$base/a"); store.save("$base/b")
        store.trim()
        assertNull(store.open("$base/old"))
        assertEquals("<p>héllo</p>", store.text("$base/b"))
    }

    @Test fun readLaterFilesAreNeverDroppedForRoom() {
        val store = PageStore(dir, maxBytes = 1)
        store.save("$base/keep"); store.save("$base/other")
        store.trim(keep = listOf("$base/keep"))
        assertEquals("<p>héllo</p>", store.text("$base/keep"))
        assertNull(store.open("$base/other"))
    }

    @Test fun aPageGoneFromTheSiteIsDropped() {
        val store = PageStore(dir)
        store.save("$base/")
        body = "gone"; status = "404 Not Found"
        assertFalse(store.save("$base/"))
        assertNull(store.open("$base/"))
    }

    @Test fun findsThePartsOfThePage() {
        val html = """<link href="/app.css"><script src="/app.js"></script><a href="/threads.html">x</a>
            <script src="//other.example/x.js"></script>{"art": "/art/a.jpg?v=1", "again": "/art/a.jpg?v=1"}"""
        assertEquals(listOf("$base/app.css", "$base/app.js", "$base/art/a.jpg?v=1"), PageStore.parts("$base/", html))
    }
}
