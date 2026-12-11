package com.tickip.threadkeeper

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/**
 * The server address, and the public address shared links point to. A blank share address uses the default.
 * Also "Check for updates", which offers Update here when GitHub has a newer version.
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)

        val url = findViewById<EditText>(R.id.url)
        val shareBase = findViewById<EditText>(R.id.share_base)
        val error = findViewById<TextView>(R.id.error)
        val saved = prefs.serverUrl
        url.setText(saved ?: "")
        // First launch: no server yet, so say what the screen wants.
        if (saved == null) findViewById<TextView>(R.id.first_run).visibility = View.VISIBLE
        shareBase.setText(prefs.shareBase)
        shareBase.hint = Prefs.DEFAULT_SHARE_BASE
        findViewById<TextView>(R.id.version).text = getString(R.string.version, BuildConfig.VERSION_NAME)

        findViewById<Button>(R.id.reset).setOnClickListener {
            shareBase.setText(Prefs.DEFAULT_SHARE_BASE)
        }

        fun save() {
            val server = Prefs.normalize(url.text.toString())
            val base = shareBase.text.toString().let { if (it.isBlank()) Prefs.DEFAULT_SHARE_BASE else Prefs.normalize(it) }
            if (server == null || base == null) {
                error.text = getString(if (server == null) R.string.bad_server else R.string.bad_share_base)
                error.visibility = View.VISIBLE
                return
            }
            prefs.shareBase = base
            if (server != prefs.serverUrl) prefs.serverUrl = server
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_SERVER_CHANGED)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            finish()
        }
        setUpUpdateCheck()

        findViewById<Button>(R.id.save).setOnClickListener { save() }
        shareBase.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                save(); true
            } else false
        }
    }

    private fun setUpUpdateCheck() {
        val check = findViewById<Button>(R.id.check_updates)
        val status = findViewById<TextView>(R.id.update_status)
        val updateNow = findViewById<Button>(R.id.update_now)

        fun offer(name: String) {
            status.text = getString(R.string.update_available, name)
            status.visibility = View.VISIBLE
            updateNow.visibility = View.VISIBLE
        }

        // Already known from an earlier check (even if its bar was dismissed).
        val known = prefs.availableVersionName
        if (known != null && prefs.availableVersionCode > BuildConfig.VERSION_CODE) offer(known)

        updateNow.setOnClickListener {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_INSTALL_UPDATE)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            finish()
        }

        // A manual check: no hourly limit, and a dismissed version comes back.
        check.setOnClickListener {
            check.isEnabled = false
            updateNow.visibility = View.GONE
            status.text = getString(R.string.update_checking)
            status.visibility = View.VISIBLE
            prefs.lastUpdateCheck = System.currentTimeMillis()
            UpdateCheck.request(prefs) { remote ->
                if (isFinishing || isDestroyed) return@request
                check.isEnabled = true
                when {
                    remote == null -> status.text = getString(R.string.update_check_failed)
                    remote.versionCode > BuildConfig.VERSION_CODE -> {
                        prefs.dismissedVersionCode = 0
                        offer(remote.versionName)
                    }
                    else -> status.text = getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME)
                }
            }
        }
    }
}
