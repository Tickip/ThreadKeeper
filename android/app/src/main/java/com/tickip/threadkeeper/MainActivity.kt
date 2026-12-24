package com.tickip.threadkeeper

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.text.format.DateUtils
import android.view.MotionEvent
import android.text.Html
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONArray

/**
 * A full-screen WebView around the Threadkeeper website.
 *
 * What it adds over a browser tab: one icon that reopens the last page,
 * the back button, pull down to refresh, and a Share button that sends the
 * public address of the page instead of the home-network one. When the server
 * can't be reached it shows the copy the WebView kept of a page opened before.
 */
class MainActivity : Activity() {

    companion object {
        const val ACTION_SERVER_CHANGED = "com.tickip.threadkeeper.SERVER_CHANGED"
        const val ACTION_RELOAD = "com.tickip.threadkeeper.RELOAD"
        const val ACTION_SHARE = "com.tickip.threadkeeper.SHARE"
        const val ACTION_THREADS = "com.tickip.threadkeeper.THREADS"
        const val ACTION_SEARCH = "com.tickip.threadkeeper.SEARCH"
        const val ACTION_CHECK_UPDATE = "com.tickip.threadkeeper.CHECK_UPDATE"
        const val ACTION_INSTALL_UPDATE = "com.tickip.threadkeeper.INSTALL_UPDATE"

        const val ACTION_READ_LATER = "com.tickip.threadkeeper.READ_LATER"
        const val EXTRA_URL = "url"

        /** How long "You're up to date" and "Couldn't check" stay on the bar. */
        private const val MESSAGE_MS = 4000L

        /**
         * How long to wait for the server before showing a saved copy. Away from home a
         * home-network address never answers, and Android itself waits minutes.
         */
        private const val SLOW_LOAD_MS = 8000L

        /** The same wait when there is no saved copy to show, only the error screen. */
        private const val NO_COPY_LOAD_MS = 20_000L
        private const val PROBE_TIMEOUT_MS = 5000
        private const val STATE_OFFLINE = "offline"

        /** Give the page time to fetch its data and pictures before saving what it used. */
        private const val SAVE_DELAY_MS = 2500L

        /** The front page is saved even when it isn't opened, at most this often. */
        private const val FRONT_PAGE_MS = 30 * 60 * 1000L

        /** Pages on the Read later list are fetched again at most this often. */
        private const val READ_LATER_MS = 24 * 60 * 60 * 1000L

        /** Every address the page has loaded, itself included. */
        private const val PAGE_FILES_JS =
            "[location.href].concat(performance.getEntriesByType('resource').map(function (e) { return e.name; }))"

        /** The site page an icon shortcut opens, or null when [action] is not one of those. */
        private fun shortcutPath(action: String?): String? = when (action) {
            ACTION_THREADS -> "/threads.html"
            ACTION_SEARCH -> "/search.html"
            else -> null
        }

        /**
         * True when the page itself, or the scrolling element under the finger,
         * is scrolled down (sites that scroll an inner element leave the
         * WebView's own scrollY at 0).
         */
        private fun scrolledJs(x: Float, y: Float) = """
            (function () {
              var s = document.scrollingElement || document.documentElement;
              if (s && s.scrollTop > 0) return true;
              var el = document.elementFromPoint($x, $y);
              while (el && el !== document.body && el !== document.documentElement) {
                if (el.scrollTop > 0) {
                  var o = getComputedStyle(el).overflowY;
                  if (o === 'auto' || o === 'scroll' || o === 'overlay') return true;
                }
                el = el.parentElement;
              }
              return false;
            })()
        """.trimIndent()

        /** When to look for a bar at the page's bottom: the site adds it a little after the page has loaded. */
        private val BOTTOM_BAR_CHECKS_MS = longArrayOf(0, 400, 1200, 3000, 6000)

        /**
         * Height in dp of a bar the page keeps at the bottom of the screen (the site's
         * "Next thread"), under the corner where the Share button sits; 0 = none.
         */
        private val BOTTOM_BAR_JS = """
            (function () {
              var h = window.innerHeight, top = h;
              var el = document.elementFromPoint(window.innerWidth - 38, h - 3);
              while (el && el !== document.body && el !== document.documentElement) {
                var p = getComputedStyle(el).position, r = el.getBoundingClientRect();
                if ((p === 'fixed' || p === 'sticky') && Math.abs(r.bottom - h) < 2) top = Math.min(top, r.top);
                el = el.parentElement;
              }
              var bar = h - top;
              return bar < h / 2 ? Math.ceil(bar) : 0;
            })()
        """.trimIndent()
    }

    private lateinit var prefs: Prefs
    private lateinit var web: WebView
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var progress: ProgressBar
    private lateinit var errorView: View
    private lateinit var errorDetail: TextView
    private lateinit var openSavedHome: Button
    private lateinit var savedBar: View
    private lateinit var savedText: TextView
    private lateinit var shareButton: ImageButton
    private lateinit var laterButton: ImageButton
    private lateinit var openLater: Button
    private lateinit var updateBar: View
    private lateinit var updateText: TextView
    private lateinit var updateAction: Button
    private lateinit var updateDismiss: Button

    private var loadedServer: String? = null

    /** Last answer from the page about inner scrolling; refreshed on every touch. */
    private var pageScrolled = false

    /** The Share shortcut arrived before a page was ready; share once it is. */
    private var shareWhenLoaded = false

    /** A "Check for updates" from the shortcut is showing "Checking…" on the bar. */
    private var manualCheckRunning = false

    /** Showing saved copies: the WebView reads only its cache until the server answers again. */
    @Volatile private var offline = false

    /** The app's own copies of pages, and the one thread that saves them. */
    private lateinit var store: PageStore
    private val saver = Executors.newSingleThreadExecutor()
    private val savePage = Runnable { saveShownPage() }

    /** The page being loaded, the address that arrived for it, and the page that failed. */
    private var pendingUrl: String? = null
    private var arrivedUrl: String? = null
    private var failedUrl: String? = null
    private var loading = false

    /** This load came from the page history, so it may be an old copy: don't note it as saved now. */
    private var fromHistory = false

    /** The screen was rebuilt from a kept state: check once that the server is there. */
    private var checkServer = false
    private var probing = false

    private val slowLoad = Runnable { pendingUrl?.let { serverTooSlow(it) } }
    private val unveil = Runnable { web.alpha = 1f }

    /** Height in px of the page's own bottom bar; the Share button stays above it. */
    private var pageBarHeight = 0
    private val findPageBar = Runnable { measurePageBar() }

    private val hideMessage = Runnable { showUpdateBarIfNeeded() }

    private val installListener = object : UpdateInstall.Listener {
        override fun onProgress(percent: Int) {
            val text = if (percent < 0) getString(R.string.update_downloading)
            else getString(R.string.update_downloading_percent, percent)
            showBar(text, action = R.string.update_cancel, dismiss = false)
        }

        override fun onDone(result: UpdateInstall.Result) {
            if (isFinishing || isDestroyed) return
            when (result) {
                is UpdateInstall.Result.Ready -> install(result.file)
                is UpdateInstall.Result.Failed -> showBar(getString(result.messageRes), action = R.string.update_download)
                UpdateInstall.Result.Cancelled -> showUpdateBarIfNeeded()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        store = PageStore(File(filesDir, "pages"))
        setContentView(R.layout.activity_main)
        web = findViewById(R.id.web)
        swipe = findViewById(R.id.swipe)
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.error)
        errorDetail = findViewById(R.id.error_detail)
        openSavedHome = findViewById(R.id.open_saved)
        savedBar = findViewById(R.id.saved_bar)
        savedText = findViewById(R.id.saved_text)
        shareButton = findViewById(R.id.share)
        openSavedHome.setOnClickListener { prefs.serverUrl?.let { openSaved(it) } }
        findViewById<Button>(R.id.saved_retry).setOnClickListener { retry() }
        findViewById<Button>(R.id.retry).setOnClickListener { retry() }
        findViewById<Button>(R.id.change_server).setOnClickListener { openSettings() }
        shareButton.setOnClickListener { sharePage() }
        laterButton = findViewById(R.id.later)
        laterButton.setOnClickListener { showLaterMenu() }
        openLater = findViewById(R.id.open_later)
        openLater.setOnClickListener { openReadLater() }
        updateBar = findViewById(R.id.update_bar)
        // The app's own bars lift the button too, so look again whenever they come or go.
        shareButton.viewTreeObserver.addOnGlobalLayoutListener { placeShareButton() }
        updateText = findViewById(R.id.update_text)
        updateAction = findViewById(R.id.update_download)
        updateDismiss = findViewById(R.id.update_dismiss)
        updateAction.setOnClickListener { if (UpdateInstall.isRunning) UpdateInstall.cancel() else startUpdate() }
        updateDismiss.setOnClickListener { dismissUpdate() }

        configureWebView()
        configureSwipe()

        // Dark or light mode switched while open: uiMode is not in the manifest's configChanges,
        // so Android rebuilds this screen with the night or day theme and colours, and the WebView
        // comes back from savedInstanceState (page, history, scroll) with the matching
        // prefers-color-scheme. savedInstanceState != null means such a rebuild, not a fresh launch.
        val rebuilt = savedInstanceState != null
        val server = prefs.serverUrl
        if (savedInstanceState?.getBoolean(STATE_OFFLINE) == true) setOffline(true)
        if (server == null) {
            // First launch: no server yet. The settings screen asks for one; onResume loads it.
            if (!rebuilt) openSettings()
        } else if (rebuilt && web.restoreState(savedInstanceState!!) != null) {
            loadedServer = server
            beginLoad(web.url, history = true)
            checkServer = true
        } else {
            loadStart(server, page = if (rebuilt) null else shortcutPath(intent?.action) ?: readLaterUrl(intent))
        }
        if (!rebuilt && intent?.action == ACTION_SHARE) shareWhenLoaded = true

        // A fresh start: APKs from earlier updates are no longer needed.
        if (!rebuilt) UpdateInstall.cleanUp(this)
        showUpdateBarIfNeeded()
        // Re-attaches a download that was running before a rebuild.
        UpdateInstall.listener = installListener
        // The automatic check runs in onResume, which follows at once.
        if (!rebuilt) when (intent?.action) {
            ACTION_CHECK_UPDATE -> checkForUpdate(manual = true)
            ACTION_INSTALL_UPDATE -> startUpdate()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.action) {
            ACTION_RELOAD -> retry()
            ACTION_SERVER_CHANGED -> prefs.serverUrl?.let { loadStart(it, ignoreLast = true) }
            ACTION_SHARE -> sharePage()
            ACTION_THREADS, ACTION_SEARCH ->
                prefs.serverUrl?.let { loadStart(it, page = shortcutPath(intent.action)) } ?: openSettings()
            ACTION_READ_LATER -> readLaterUrl(intent)?.let { openPage(it) }
            ACTION_CHECK_UPDATE -> checkForUpdate(manual = true)
            ACTION_INSTALL_UPDATE -> startUpdate()
        }
    }

    override fun onResume() {
        super.onResume()
        showLaterState()
        web.onResume()
        if (!isBarBusy()) showUpdateBarIfNeeded()
        checkForUpdate(manual = false)
        val server = prefs.serverUrl ?: return
        if (Prefs.origin(server) != Prefs.origin(loadedServer)) loadStart(server, ignoreLast = true)
        else if (offline || checkServer) probeServer()
    }

    override fun onPause() {
        web.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    /** Turned, folded or split: the page's bottom bar may be taller or lower now. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        for (wait in longArrayOf(300, 1200)) web.postDelayed(findPageBar, wait)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
        outState.putBoolean(STATE_OFFLINE, offline)
    }

    override fun onDestroy() {
        if (UpdateInstall.listener === installListener) UpdateInstall.listener = null
        updateBar.removeCallbacks(hideMessage)
        web.removeCallbacks(slowLoad)
        web.removeCallbacks(unveil)
        web.removeCallbacks(findPageBar)
        web.removeCallbacks(savePage)
        saver.shutdownNow()
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Activity back handling; targetSdk 34 still delivers it")
    override fun onBackPressed() {
        // The wanted page never came, so the one before it is still there under the error screen.
        if (errorView.visibility == View.VISIBLE && !web.url.isNullOrEmpty() && web.url != failedUrl) {
            failedUrl = null
            hideError()
            return
        }
        val steps = stepsBack()
        if (steps == 0) {
            // At the first page: put the app in the background instead of closing it.
            moveTaskToBack(true)
            return
        }
        hideError()
        val history = web.copyBackForwardList()
        beginLoad(history.getItemAtIndex(history.currentIndex - steps)?.url, history = true)
        web.goBackOrForward(-steps)
    }

    /** How far Back goes; on saved copies it steps over pages that have none. 0 = nowhere. */
    private fun stepsBack(): Int {
        if (!web.canGoBack()) return 0
        if (!offline) return 1
        val history = web.copyBackForwardList()
        val saved = prefs.savedPages
        for (i in history.currentIndex - 1 downTo 0) {
            val url = history.getItemAtIndex(i)?.url ?: continue
            if (url != web.url && (SavedPages.has(saved, url) || ReadLater.has(prefs.readLater, url))) return history.currentIndex - i
        }
        return 0
    }

    // ── loading ────────────────────────────────────────────────────────

    /** Open the site: [page] when given (a shortcut), else the last page, else the front page. */
    private fun loadStart(server: String, ignoreLast: Boolean = false, page: String? = null) {
        loadedServer = server
        hideError()
        setOffline(false)
        val last = prefs.lastUrl
        val target = page?.let { Prefs.page(server, it) }
            ?: if (!ignoreLast && last != null && Prefs.origin(last) == Prefs.origin(server)) last else server
        beginLoad(target)
        web.loadUrl(target)
    }

    /** Load the page on screen, or the one that failed, from the server. */
    private fun retry() {
        hideError()
        setOffline(false)
        val shown = web.url
        val target = failedUrl ?: shown
        if (target.isNullOrEmpty() || target == "about:blank") {
            prefs.serverUrl?.let { loadStart(it) }
        } else {
            beginLoad(target)
            if (target == shown) web.reload() else web.loadUrl(target)
        }
    }

    // ── saved copies, when the server can't be reached ─────────────────

    /** Call before every page load: gives the server a limited time to answer. */
    private fun beginLoad(url: String?, history: Boolean = false) {
        web.removeCallbacks(slowLoad)
        pendingUrl = url
        arrivedUrl = null
        failedUrl = null
        fromHistory = history
        loading = true
        if (!offline && url != null) {
            val saved = savedCopy(url) != null
            web.postDelayed(slowLoad, if (saved) SLOW_LOAD_MS else NO_COPY_LOAD_MS)
        }
    }

    private fun serverTooSlow(url: String) {
        if (openSaved(url)) return
        web.stopLoading()
        progress.visibility = View.GONE
        shareWhenLoaded = false
        failedUrl = url
        showError(getString(R.string.no_answer))
    }

    private fun setOffline(on: Boolean) {
        offline = on
        web.settings.cacheMode = if (on) WebSettings.LOAD_CACHE_ONLY else WebSettings.LOAD_DEFAULT
        if (!on) savedBar.visibility = View.GONE
    }

    /** Show the saved copy of [url]; false when there is none. */
    private fun openSaved(url: String): Boolean {
        val hit = savedCopy(url) ?: return false
        hideError()
        setOffline(true)
        swipe.isRefreshing = false
        progress.visibility = View.GONE
        showSavedBar(hit.time)
        web.stopLoading()
        beginLoad(hit.url)
        web.loadUrl(hit.url)
        return true
    }

    private fun showSavedBar(time: Long) {
        val day = if (DateUtils.isToday(time)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
        val at = DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_TIME or day)
        savedText.text = getString(R.string.saved_copy, at)
        savedBar.visibility = View.VISIBLE
    }

    /**
     * Ask the server quietly. On saved copies, load the page again once it answers.
     * After a rebuild the page may be an old copy: if there is no answer, say so.
     */
    private fun probeServer() {
        val server = prefs.serverUrl ?: return
        if (probing) return
        probing = true
        Thread {
            val answers = try {
                val conn = URL(server).openConnection() as HttpURLConnection
                conn.connectTimeout = PROBE_TIMEOUT_MS
                conn.readTimeout = PROBE_TIMEOUT_MS
                try { conn.responseCode in 200..399 } finally { conn.disconnect() }
            } catch (_: Exception) {
                false
            }
            runOnUiThread {
                probing = false
                if (isFinishing || isDestroyed || server != prefs.serverUrl) return@runOnUiThread
                val rebuilt = checkServer
                checkServer = false
                if (answers && offline) retry()
                else if (!answers && rebuilt && !offline && errorView.visibility != View.VISIBLE) {
                    web.url?.let { openSaved(it) }
                }
            }
        }.apply { isDaemon = true; name = "server-probe" }.start()
    }

    /** The page [url] did not load: show its saved copy, or say what went wrong. */
    private fun loadFailed(url: String, detail: String) {
        web.removeCallbacks(slowLoad)
        progress.visibility = View.GONE
        failedUrl = url
        val hit = if (isInternal(url)) savedCopy(url) else null
        when {
            // On saved copies already, and this very page is not in the cache (any more).
            offline && (hit == null || SavedPages.key(hit.url) == SavedPages.key(url)) -> {
                shareWhenLoaded = false
                showError(getString(R.string.not_saved))
                probeServer()
            }
            hit != null -> {
                // Keep the WebView's own error page out of sight while the copy loads.
                web.alpha = 0f
                web.removeCallbacks(unveil)
                web.postDelayed(unveil, 600)
                web.post { openSaved(url) }
            }
            else -> {
                shareWhenLoaded = false
                showError(detail)
            }
        }
    }

    /** Keep the app's own copy of the page on screen, and of the front page. */
    private fun saveShownPage() {
        val server = prefs.serverUrl ?: return
        if (offline || !isInternal(web.url)) return
        web.evaluateJavascript(PAGE_FILES_JS) { result ->
            val urls = try {
                val list = JSONArray(result)
                (0 until list.length()).map { list.getString(it).substringBefore('#') }
            } catch (_: Exception) {
                emptyList()
            }.filter { isInternal(it) }.distinct()
            // urls[0] is the page these files belong to, even if another one is loading by now.
            if (urls.isNotEmpty() && ReadLater.has(prefs.readLater, urls[0])) {
                val title = if (SavedPages.key(web.url.orEmpty()) == urls[0]) web.title else null
                prefs.readLater = ReadLater.update(prefs.readLater, urls[0], title, urls)
            }
            if (saver.isShutdown) return@evaluateJavascript
            saver.execute {
                for (url in urls) if (!offline) store.save(url)
                if (!offline && System.currentTimeMillis() - store.time(server) > FRONT_PAGE_MS) saveFrontPage(server)
                refreshReadLater()
                store.trim(keep = ReadLater.items(prefs.readLater).flatMap { it.files })
            }
        }
    }

    /** Keep the pages on the list up to date, so a correction on the site reaches them too. */
    private fun refreshReadLater() {
        val old = System.currentTimeMillis() - READ_LATER_MS
        for (item in ReadLater.items(prefs.readLater)) {
            if (offline) return
            if (!isInternal(item.url) || store.time(item.url) > old) continue
            item.files.forEach { store.save(it) }
            val html = store.open(item.url)?.content?.use { it.readBytes().toString(Charsets.UTF_8) } ?: continue
            val title = Regex("<title>([^<]*)</title>").find(html)?.groupValues?.get(1) ?: continue
            runOnUiThread {
                prefs.readLater = ReadLater.update(prefs.readLater, item.url, Html.fromHtml(title, 0).toString(), item.files)
            }
        }
    }

    /** The saved copy of [url]: a page opened before, or one on the Read later list. */
    private fun savedCopy(url: String): SavedPages.Hit? =
        SavedPages.find(prefs.savedPages, url)
            ?: if (ReadLater.has(prefs.readLater, url) && store.time(url) > 0) SavedPages.Hit(url, store.time(url)) else null

    // ── read later ─────────────────────────────────────────────────────

    private fun showLaterMenu() {
        val url = web.url
        val menu = PopupMenu(this, laterButton)
        if (isInternal(url) && ReadLater.canAdd(url)) {
            val on = ReadLater.has(prefs.readLater, url)
            menu.menu.add(if (on) R.string.read_later_remove else R.string.read_later_add).setOnMenuItemClickListener {
                if (on) prefs.readLater = ReadLater.remove(prefs.readLater, url!!) else addToReadLater(url!!)
                showLaterState()
                true
            }
        }
        menu.menu.add(laterLabel()).setOnMenuItemClickListener { openReadLater(); true }
        menu.show()
    }

    private fun addToReadLater(url: String) {
        if (ReadLater.items(prefs.readLater).size >= ReadLater.MAX) {
            Toast.makeText(this, R.string.read_later_full, Toast.LENGTH_SHORT).show()
            return
        }
        prefs.readLater = ReadLater.add(prefs.readLater, url, web.title, System.currentTimeMillis())
        Toast.makeText(this, R.string.read_later_saved, Toast.LENGTH_SHORT).show()
        web.removeCallbacks(savePage)
        saveShownPage()
    }

    private fun laterCount() = ReadLater.items(prefs.readLater).count { isInternal(it.url) }

    private fun laterLabel(): String = laterCount().let {
        if (it == 0) getString(R.string.read_later) else getString(R.string.read_later_count, it)
    }

    /** A filled bookmark on a page that is on the list. */
    private fun showLaterState() {
        laterButton.setImageResource(if (ReadLater.has(prefs.readLater, web.url)) R.drawable.ic_later_on else R.drawable.ic_later)
        openLater.text = laterLabel()
        openLater.visibility = if (laterCount() > 0) View.VISIBLE else View.GONE
    }

    private fun openReadLater() {
        startActivity(Intent(this, ReadLaterActivity::class.java))
    }

    /** The page a tap on the list asked for; other apps can send this intent too, so only pages on the list count. */
    private fun readLaterUrl(intent: Intent?): String? =
        intent?.takeIf { it.action == ACTION_READ_LATER }?.getStringExtra(EXTRA_URL)
            ?.takeIf { isInternal(it) && ReadLater.has(prefs.readLater, it) }

    /** Open [url] on the server, or its saved copy while the server is away. */
    private fun openPage(url: String) {
        hideError()
        beginLoad(url)
        web.loadUrl(url)
    }

    private fun saveFrontPage(server: String) {
        if (!store.save(server)) return
        val html = store.open(server)?.content?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return
        PageStore.parts(server, html).forEach { store.save(it) }
        val now = System.currentTimeMillis()
        runOnUiThread {
            if (server == prefs.serverUrl) prefs.savedPages = SavedPages.record(prefs.savedPages, server, now)
        }
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun isInternal(url: String?): Boolean =
        url != null && Prefs.origin(url) != null && Prefs.origin(url) == Prefs.origin(prefs.serverUrl)

    private fun openExternally(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.no_app_for, uri.toString()), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showError(detail: String) {
        errorDetail.text = "${prefs.serverUrl}\n$detail"
        errorView.visibility = View.VISIBLE
        savedBar.visibility = View.GONE
        val home = prefs.serverUrl
        val homeSaved = home != null && SavedPages.find(prefs.savedPages, home) != null &&
            SavedPages.key(home) != failedUrl?.let { SavedPages.key(it) }
        openSavedHome.visibility = if (homeSaved) View.VISIBLE else View.GONE
        shareButton.visibility = View.GONE
        laterButton.visibility = View.GONE
        showLaterState()
        swipe.isRefreshing = false
    }

    private fun hideError() {
        errorView.visibility = View.GONE
        shareButton.visibility = View.VISIBLE
        laterButton.visibility = View.VISIBLE
    }

    // ── the Share button's place ───────────────────────────────────────

    /** Ask the page how tall its bottom bar is, and keep the Share button above it. */
    private fun measurePageBar() {
        web.evaluateJavascript(BOTTOM_BAR_JS) { result ->
            pageBarHeight = ((result?.toFloatOrNull() ?: 0f) * resources.displayMetrics.density).toInt()
            placeShareButton()
        }
    }

    private fun placeShareButton() {
        val ownBars = listOf(savedBar, updateBar).sumOf { if (it.visibility == View.VISIBLE) it.height else 0 }
        val margins = shareButton.layoutParams as ViewGroup.MarginLayoutParams
        val bottom = margins.topMargin + maxOf(0, pageBarHeight - ownBars)
        if (margins.bottomMargin == bottom) return
        margins.bottomMargin = bottom
        shareButton.layoutParams = margins
    }

    // ── share out ──────────────────────────────────────────────────────

    /** Share the page on screen through Android's share sheet, with its public address. */
    private fun sharePage() {
        val current = web.url
        if (current.isNullOrEmpty() || current == "about:blank" || errorView.visibility == View.VISIBLE) {
            Toast.makeText(this, R.string.share_nothing, Toast.LENGTH_SHORT).show()
            return
        }
        val link = Prefs.shareUrl(current, prefs.serverUrl, prefs.shareBase)
        val title = web.title?.takeIf { it.isNotBlank() && it != current } ?: getString(R.string.app_name)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, title)
            putExtra(Intent.EXTRA_TEXT, link)
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.share_with)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.share_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    // ── newer version on GitHub ────────────────────────────────────────

    private fun isBarBusy() = manualCheckRunning || UpdateInstall.isRunning

    /**
     * Ask GitHub for version.json on a background thread. Automatic checks run at most
     * once an hour and fail silently; a [manual] one (the shortcut) always runs, shows
     * "Checking…", then the result, and brings back a dismissed version.
     */
    private fun checkForUpdate(manual: Boolean) {
        val now = System.currentTimeMillis()
        if (!UpdateCheck.isDue(now, prefs.lastUpdateCheck, manual)) return
        if (manual && UpdateInstall.isRunning) return
        prefs.lastUpdateCheck = now
        if (manual) {
            manualCheckRunning = true
            showBar(getString(R.string.update_checking), action = null, dismiss = false)
        }
        UpdateCheck.request(prefs) { remote ->
            if (isFinishing || isDestroyed) return@request
            if (manual) manualCheckRunning = false
            if (UpdateInstall.isRunning || manualCheckRunning) return@request
            when {
                !manual -> showUpdateBarIfNeeded()
                remote == null -> showMessage(getString(R.string.update_check_failed))
                remote.versionCode > BuildConfig.VERSION_CODE -> {
                    prefs.dismissedVersionCode = 0
                    showUpdateBarIfNeeded()
                }
                else -> showMessage(getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME))
            }
        }
    }

    private fun showUpdateBarIfNeeded() {
        updateBar.removeCallbacks(hideMessage)
        val code = prefs.availableVersionCode
        val name = prefs.availableVersionName
        if (name != null && UpdateCheck.shouldShow(code, BuildConfig.VERSION_CODE, prefs.dismissedVersionCode)) {
            showBar(getString(R.string.update_available, name), action = R.string.update_download)
        } else {
            updateBar.visibility = View.GONE
        }
    }

    /** The bar with [text], an optional action button ([action] = its label) and the × when [dismiss]. */
    private fun showBar(text: String, action: Int?, dismiss: Boolean = true) {
        updateBar.removeCallbacks(hideMessage)
        updateText.text = text
        if (action != null) updateAction.setText(action)
        updateAction.visibility = if (action != null) View.VISIBLE else View.GONE
        updateDismiss.visibility = if (dismiss) View.VISIBLE else View.GONE
        updateBar.visibility = View.VISIBLE
    }

    /** A short note on the bar that goes away by itself. */
    private fun showMessage(text: String) {
        showBar(text, action = null)
        updateBar.postDelayed(hideMessage, MESSAGE_MS)
    }

    private fun dismissUpdate() {
        prefs.dismissedVersionCode = prefs.availableVersionCode
        updateBar.removeCallbacks(hideMessage)
        updateBar.visibility = View.GONE
    }

    /** "Update": download, check, then open Android's installer. */
    private fun startUpdate() {
        if (UpdateInstall.isRunning) return
        showBar(getString(R.string.update_downloading), action = R.string.update_cancel, dismiss = false)
        UpdateInstall.start(this)
    }

    /** Android's installer asks for permission to install from this app itself, if it needs to. */
    private fun install(apk: File) {
        try {
            startActivity(UpdateInstall.installIntent(this, apk))
            showUpdateBarIfNeeded()
        } catch (_: Exception) {
            showBar(getString(R.string.update_no_installer), action = R.string.update_download)
        }
    }

    // ── pull down to refresh ───────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private fun configureSwipe() {
        swipe.setColorSchemeResources(R.color.accent)
        swipe.setProgressBackgroundColorSchemeResource(R.color.surface)
        // Only when the page is at the very top: the WebView's own scroll, or
        // an inner scrolling element the page uses instead.
        swipe.setOnChildScrollUpCallback { _, _ -> web.scrollY > 0 || pageScrolled }
        web.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val density = resources.displayMetrics.density
                web.evaluateJavascript(scrolledJs(event.x / density, event.y / density)) { result ->
                    pageScrolled = result == "true"
                }
                measurePageBar()
            }
            false
        }
        swipe.setOnRefreshListener {
            if (prefs.serverUrl != null) retry() else { swipe.isRefreshing = false; openSettings() }
        }
    }

    // ── WebView setup ──────────────────────────────────────────────────

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            builtInZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = "$userAgentString ThreadkeeperApp/${BuildConfig.VERSION_NAME}"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        // The page's own background until it paints, so dark mode has no white flash.
        // The page picks its colours from prefers-color-scheme, which WebView takes from the
        // theme's isLightTheme (targetSdk 33+). Algorithmic darkening stays off (the default):
        // the site has its own dark styles.
        web.setBackgroundColor(getColor(R.color.bg))

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                return when {
                    isInternal(uri.toString()) -> {
                        if (request.isForMainFrame) beginLoad(uri.toString())
                        false
                    }
                    uri.scheme == "http" || uri.scheme == "https" -> { openExternally(uri); true }
                    uri.scheme == "about" || uri.scheme == "data" || uri.scheme == "blob" -> false
                    else -> { openExternally(uri); true }
                }
            }

            /** On saved copies: answer from the app's own files; null leaves it to the WebView's cache. */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!offline || request.method != "GET") return null
                val url = request.url.toString()
                if (!isInternal(url)) return null
                val copy = store.open(url) ?: return null
                return WebResourceResponse(copy.type, copy.charset, 200, "OK", mapOf("Cache-Control" to "no-store"), copy.content)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                progress.visibility = View.VISIBLE
                pageScrolled = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress.visibility = View.GONE
                swipe.isRefreshing = false
                web.removeCallbacks(findPageBar)
                BOTTOM_BAR_CHECKS_MS.forEach { web.postDelayed(findPageBar, it) }
                // Also called for loads that failed or were cut off by a newer one; those don't count.
                if (url == null || url != arrivedUrl || url == failedUrl) return
                loading = false
                rememberUrl(view.url)
                if (isInternal(url)) {
                    val pages = prefs.savedPages
                    if (offline) {
                        savedCopy(url)?.let { showSavedBar(it.time) }
                    } else if (!fromHistory) {
                        prefs.savedPages = SavedPages.record(pages, url, System.currentTimeMillis())
                    }
                    if (!offline) {
                        web.removeCallbacks(savePage)
                        web.postDelayed(savePage, SAVE_DELAY_MS)
                    }
                }
                if (shareWhenLoaded && errorView.visibility != View.VISIBLE) {
                    shareWhenLoaded = false
                    sharePage()
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                // The server answered (or the page only changed its address): no need for the saved copy.
                web.removeCallbacks(slowLoad)
                if (arrivedUrl == null) arrivedUrl = url
                // Pages that change address without a full load; remember those too.
                if ((!loading || fromHistory) && url != failedUrl) rememberUrl(url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    loadFailed(request.url.toString(), error.description?.toString() ?: getString(R.string.error_generic))
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                // The site's own "not found" or "busy" page: show it, but don't count it as saved.
                if (request.isForMainFrame) failedUrl = request.url.toString()
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                if (newProgress >= 100) progress.visibility = View.GONE
            }

            /** window.open / target=_blank: same-server pages load here, others go to the browser. */
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val probe = WebView(this@MainActivity)
                probe.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url
                        if (isInternal(url.toString())) { beginLoad(url.toString()); web.loadUrl(url.toString()) } else openExternally(url)
                        v.destroy()
                        return true
                    }
                }
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = probe
                resultMsg.sendToTarget()
                return true
            }
        }
    }

    private fun rememberUrl(url: String?) {
        if (url != null && isInternal(url)) prefs.lastUrl = url
        showLaterState()
    }
}
