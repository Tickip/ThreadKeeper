package com.tickip.threadkeeper

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** The server address, and the public address shared links point to. Blank fields use the built-in defaults. */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)

        val url = findViewById<EditText>(R.id.url)
        val shareBase = findViewById<EditText>(R.id.share_base)
        val error = findViewById<TextView>(R.id.error)
        url.setText(prefs.serverUrl)
        url.hint = Prefs.DEFAULT_SERVER
        shareBase.setText(prefs.shareBase)
        shareBase.hint = Prefs.DEFAULT_SHARE_BASE
        findViewById<TextView>(R.id.version).text = getString(R.string.version, BuildConfig.VERSION_NAME)

        findViewById<Button>(R.id.reset).setOnClickListener {
            url.setText(Prefs.DEFAULT_SERVER)
            shareBase.setText(Prefs.DEFAULT_SHARE_BASE)
        }

        fun save() {
            val server = url.text.toString().let { if (it.isBlank()) Prefs.DEFAULT_SERVER else Prefs.normalize(it) }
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
        findViewById<Button>(R.id.save).setOnClickListener { save() }
        shareBase.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                save(); true
            } else false
        }
    }
}
