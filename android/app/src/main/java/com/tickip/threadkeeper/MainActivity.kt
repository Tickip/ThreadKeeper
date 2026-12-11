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
import android.provider.Settings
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
import java.io.File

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
        const val ACTION_CHECK_UPDATE = "com.tickip.threadkeeper.CHECK_UPDATE"
        const val ACTION_INSTALL_UPDATE = "com.tickip.threadkeeper.INSTALL_UPDATE"

        /** How long "You're up to date" and "Couldn't check" stay on the bar. */
        private const val MESSAGE_MS = 4000L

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
    private lateinit var updateAction: Button
    private lateinit var updateDismiss: Button

    private var loadedServer: String? = null

    /** Last answer from the page about inner scrolling; refreshed on every touch. */
    private var pageScrolled = false

    /** The Share shortcut arrived before a page was ready; share once it is. */
    private var shareWhenLoaded = false

    /** A "Check for updates" from the shortcut is showing "Checking…" on the bar. */
    private var manualCheckRunning = false

    /** Sent to Android's "Install unknown apps" screen; carry on when the user comes back. */
    private var waitingForInstallPermission = false

    /** A downloaded, checked APK held back until install permission is given. */
    private var readyApk: File? = null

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
        if (server == null) {
            // First launch: no server yet. The settings screen asks for one; onResume loads it.
            if (!rebuilt) openSettings()
        } else if (rebuilt && web.restoreState(savedInstanceState!!) != null) {
            loadedServer = server
        } else {
            loadStart(server)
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
            ACTION_CHECK_UPDATE -> checkForUpdate(manual = true)
            ACTION_INSTALL_UPDATE -> startUpdate()
        }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        resumeUpdate()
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
        if (UpdateInstall.listener === installListener) UpdateInstall.listener = null
        updateBar.removeCallbacks(hideMessage)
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

    /** Back in the app: carry on after the install-permission screen, refresh the bar, check (gated). */
    private fun resumeUpdate() {
        if (waitingForInstallPermission) {
            waitingForInstallPermission = false
            val apk = readyApk
            readyApk = null
            if (packageManager.canRequestPackageInstalls()) {
                if (apk != null && apk.exists()) install(apk) else startUpdate()
                return
            }
        }
        if (!isBarBusy()) showUpdateBarIfNeeded()
        checkForUpdate(manual = false)
    }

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

    /** "Update": download, check and install; asks for install permission first if needed. */
    private fun startUpdate() {
        if (UpdateInstall.isRunning) return
        if (!packageManager.canRequestPackageInstalls()) {
            askInstallPermission()
            return
        }
        showBar(getString(R.string.update_downloading), action = R.string.update_cancel, dismiss = false)
        UpdateInstall.start(this)
    }

    private fun install(apk: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            readyApk = apk
            askInstallPermission()
            return
        }
        try {
            startActivity(UpdateInstall.installIntent(this, apk))
            showUpdateBarIfNeeded()
        } catch (_: Exception) {
            showBar(getString(R.string.update_no_installer), action = R.string.update_download)
        }
    }

    /** Android asks once per app: "Install unknown apps" for Threadkeeper. */
    private fun askInstallPermission() {
        Toast.makeText(this, R.string.update_allow_installs, Toast.LENGTH_LONG).show()
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            waitingForInstallPermission = true
        } catch (_: ActivityNotFoundException) {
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
