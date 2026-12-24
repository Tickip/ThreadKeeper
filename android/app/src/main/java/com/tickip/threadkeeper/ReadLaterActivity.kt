package com.tickip.threadkeeper

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView

/** The "Read later" list: tap a page to open it, × to take it off. */
class ReadLaterActivity : Activity() {
    private lateinit var prefs: Prefs
    private var items = emptyList<ReadLater.Item>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView ?: layoutInflater.inflate(R.layout.item_read_later, parent, false)
            val item = items[position]
            row.findViewById<TextView>(R.id.title).text = item.title
            row.findViewById<TextView>(R.id.added).text = getString(
                R.string.read_later_added,
                DateUtils.formatDateTime(this@ReadLaterActivity, item.added, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH),
            )
            row.findViewById<View>(R.id.open).setOnClickListener { open(item) }
            row.findViewById<View>(R.id.remove).apply {
                contentDescription = getString(R.string.read_later_remove_named, item.title)
                setOnClickListener {
                    prefs.readLater = ReadLater.remove(prefs.readLater, item.url)
                    show()
                }
            }
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_read_later)
        prefs = Prefs(this)
        findViewById<ListView>(R.id.list).apply {
            emptyView = this@ReadLaterActivity.findViewById(R.id.empty)
            adapter = this@ReadLaterActivity.adapter
        }
        show()
    }

    private fun show() {
        // Only pages of the server in use can be opened.
        val origin = Prefs.origin(prefs.serverUrl)
        items = ReadLater.items(prefs.readLater).filter { Prefs.origin(it.url) == origin }
        adapter.notifyDataSetChanged()
    }

    private fun open(item: ReadLater.Item) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(MainActivity.ACTION_READ_LATER)
                .putExtra(MainActivity.EXTRA_URL, item.url)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
