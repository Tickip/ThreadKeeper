package com.tickip.threadkeeper

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/**
 * A full-screen WebView around the Threadkeeper website.
 *
 * What it adds over a browser tab: one icon that reopens the last page,
 * the back button, pull down to refresh, and a Share button that sends the
 * public address of the page instead of the home-network one.
 */
class MainActivity : Activity() {

    companion object {
        const val ACTION_SERVER_CHANGED = "com.tickip.threadkeeper.SERVER_CHANGED"
        const val ACTION_RELOAD = "com.tickip.threadkeeper.RELOAD"
        const val ACTION_SHARE = "com.tickip.threadkeeper.SHARE"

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
    }

    private lateinit var prefs: Prefs
    private lateinit var web: WebView
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var progress: ProgressBar
    private lateinit var errorView: View
    private lateinit var errorDetail: TextView
    private lateinit var shareButton: ImageButton
    private lateinit var updateBar: View
    private lateinit var updateText: TextView

    private var loadedServer: String? = null

    /** Last answer from the page about inner scrolling; refreshed on every touch. */
    private var pageScrolled = false

    /** The Share shortcut arrived before a page was ready; share once it is. */
    private var shareWhenLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)
        web = findViewById(R.id.web)
        swipe = findViewById(R.id.swipe)
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.error)
        errorDetail = findViewById(R.id.error_detail)
        shareButton = findViewById(R.id.share)
        findViewById<Button>(R.id.retry).setOnClickListener { retry() }
        findViewById<Button>(R.id.change_server).setOnClickListener { openSettings() }
        shareButton.setOnClickListener { sharePage() }
        updateBar = findViewById(R.id.update_bar)
        updateText = findViewById(R.id.update_text)
        findViewById<Button>(R.id.update_download).setOnClickListener { openExternally(Uri.parse(UpdateCheck.APK_URL)) }
        findViewById<Button>(R.id.update_dismiss).setOnClickListener { dismissUpdate() }

        configureWebView()
        configureSwipe()

        // Dark or light mode switched while open: uiMode is not in the manifest's configChanges,
        // so Android rebuilds this screen with the night or day theme and colours, and the WebView
        // comes back from savedInstanceState (page, history, scroll) with the matching
        // prefers-color-scheme. savedInstanceState != null means such a rebuild, not a fresh launch.
        val rebuilt = savedInstanceState != null
        val server = prefs.serverUrl
        if (server == null) {
            // First launch: no server yet. The settings screen asks for one; onResume loads it.
            if (!rebuilt) openSettings()
        } else if (rebuilt && web.restoreState(savedInstanceState!!) != null) {
            loadedServer = server
        } else {
            loadStart(server)
        }
        if (!rebuilt && intent?.action == ACTION_SHARE) shareWhenLoaded = true

        showUpdateBarIfNeeded()
        checkForUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.action) {
            ACTION_RELOAD -> retry()
            ACTION_SERVER_CHANGED -> prefs.serverUrl?.let { loadStart(it, ignoreLast = true) }
            ACTION_SHARE -> sharePage()
        }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        val server = prefs.serverUrl ?: return
        if (Prefs.origin(server) != Prefs.origin(loadedServer)) loadStart(server, ignoreLast = true)
    }

    override fun onPause() {
        web.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Activity back handling; targetSdk 34 still delivers it")
    override fun onBackPressed() {
        when {
            errorView.visibility == View.VISIBLE && web.canGoBack() -> { hideError(); web.goBack() }
            web.canGoBack() -> web.goBack()
            // At the first page: put the app in the background instead of closing it.
            else -> moveTaskToBack(true)
        }
    }

    // ── loading ────────────────────────────────────────────────────────

    private fun loadStart(server: String, ignoreLast: Boolean = false) {
        loadedServer = server
        hideError()
        val last = prefs.lastUrl
        val target = if (!ignoreLast && last != null && Prefs.origin(last) == Prefs.origin(server)) last else server
        web.loadUrl(target)
    }

    private fun retry() {
        hideError()
        val current = web.url
        if (current.isNullOrEmpty() || current == "about:blank") prefs.serverUrl?.let { loadStart(it) } else web.reload()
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
        shareButton.visibility = View.GONE
        swipe.isRefreshing = false
    }

    private fun hideError() {
        errorView.visibility = View.GONE
        shareButton.visibility = View.VISIBLE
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

    /** Ask GitHub for version.json at most every 6 hours, on a background thread; failures are silent. */
    private fun checkForUpdate() {
        val now = System.currentTimeMillis()
        if (!UpdateCheck.isDue(now, prefs.lastUpdateCheck)) return
        prefs.lastUpdateCheck = now
        Thread {
            val remote = UpdateCheck.fetch() ?: return@Thread
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                prefs.availableVersionCode = remote.versionCode
                prefs.availableVersionName = remote.versionName
                showUpdateBarIfNeeded()
            }
        }.apply { isDaemon = true; name = "update-check" }.start()
    }

    private fun showUpdateBarIfNeeded() {
        val code = prefs.availableVersionCode
        val name = prefs.availableVersionName
        if (name != null && UpdateCheck.shouldShow(code, BuildConfig.VERSION_CODE, prefs.dismissedVersionCode)) {
            updateText.text = getString(R.string.update_available, name)
            updateBar.visibility = View.VISIBLE
        } else {
            updateBar.visibility = View.GONE
        }
    }

    private fun dismissUpdate() {
        prefs.dismissedVersionCode = prefs.availableVersionCode
        updateBar.visibility = View.GONE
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
            }
            false
        }
        swipe.setOnRefreshListener {
            hideError()
            val current = web.url
            val server = prefs.serverUrl
            when {
                !current.isNullOrEmpty() && current != "about:blank" -> web.reload()
                server != null -> loadStart(server)
                else -> { swipe.isRefreshing = false; openSettings() }
            }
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
                    isInternal(uri.toString()) -> false
                    uri.scheme == "http" || uri.scheme == "https" -> { openExternally(uri); true }
                    uri.scheme == "about" || uri.scheme == "data" || uri.scheme == "blob" -> false
                    else -> { openExternally(uri); true }
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                progress.visibility = View.VISIBLE
                pageScrolled = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress.visibility = View.GONE
                swipe.isRefreshing = false
                rememberUrl(url)
                if (shareWhenLoaded && errorView.visibility != View.VISIBLE) {
                    shareWhenLoaded = false
                    sharePage()
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                // Pages that change address without a full load; remember those too.
                rememberUrl(url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    progress.visibility = View.GONE
                    shareWhenLoaded = false
                    showError(error.description?.toString() ?: getString(R.string.error_generic))
                }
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
                        if (isInternal(url.toString())) web.loadUrl(url.toString()) else openExternally(url)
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
    }
}
