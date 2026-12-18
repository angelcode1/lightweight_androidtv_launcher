package com.tvlauncher

import android.app.Activity
import android.content.ComponentName
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.util.LinkedHashSet
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class AppSelectionActivity : Activity() {
    private lateinit var repository: AppRepository
    private lateinit var listView: ListView
    private lateinit var badge: TextView
    private lateinit var search: EditText
    private lateinit var adapter: EntryAdapter

    private val selected = LinkedHashSet<String>()
    private var allEntries: List<AppEntry> = emptyList()
    private val iconWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>())
    private var query: String = ""
    private var movingId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = AppRepository(this)
        selected.addAll(repository.getSelectedIds())

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(30), dp(22), dp(30), dp(22))
            setBackgroundColor(Color.rgb(14, 14, 18))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = getString(R.string.select_apps)
            setTextColor(Color.WHITE)
            textSize = 26f
        }
        header.addView(
            title,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        badge = TextView(this).apply {
            setTextColor(Color.LTGRAY)
            textSize = 16f
            setPadding(dp(12), 0, dp(16), 0)
        }
        header.addView(badge)

        val done = Button(this).apply {
            text = getString(R.string.done)
            isFocusable = true
            setOnClickListener {
                repository.saveSelectedIds(selected)
                finish()
            }
        }
        header.addView(done)

        root.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        search = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(
            search,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(10)
            }
        )

        listView = ListView(this).apply {
            dividerHeight = 0
            isFocusable = true
        }
        adapter = EntryAdapter()
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val entry = adapter.getItem(position)
            if (selected.contains(entry.id)) {
                selected.remove(entry.id)
            } else {
                if (selected.size >= AppRepository.MAX_APPS) {
                    Toast.makeText(
                        this,
                        getString(R.string.slot_limit_reached, AppRepository.MAX_APPS),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnItemClickListener
                }
                selected.add(entry.id)
            }
            updateBadge()
            applyFilter()
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            val entry = adapter.getItem(position)
            if (query.isNotEmpty() || !selected.contains(entry.id)) {
                return@setOnItemLongClickListener false
            }
            movingId = entry.id
            adapter.notifyDataSetChanged()
            Toast.makeText(this, R.string.move_hint, Toast.LENGTH_SHORT).show()
            true
        }

        root.addView(
            listView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
        updateBadge()

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) = Unit

            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {
                query = s?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                applyFilter()
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        val initialPins = selected.toList()
        Thread {
            val loaded = repository.queryLaunchableApps()
            val launchableIds = loaded.mapTo(HashSet()) { it.id }
            val unavailable = initialPins.filterNot { it in launchableIds }.mapNotNull { id ->
                val component = ComponentName.unflattenFromString(id) ?: return@mapNotNull null
                AppEntry(component, component.packageName, component.packageName, component.className,
                    isTvApp = false, available = false)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                allEntries = loaded + unavailable
                applyFilter()
                listView.requestFocus()
            }
        }.start()
    }

    private fun updateBadge() {
        badge.text = getString(
            R.string.selected_badge,
            selected.size,
            AppRepository.MAX_APPS
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val id = movingId ?: return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    moveSelected(id, if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK -> {
                // Key-ups pass through: the one ending the long-press must not reach the list as a click.
                if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
                if (event.repeatCount == 0) {
                    movingId = null
                    adapter.notifyDataSetChanged()
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun moveSelected(id: String, offset: Int) {
        val reordered = GazelleLogic.moveId(selected.toList(), id, offset)
        if (reordered == selected.toList()) return
        val top = listView.selectedView?.top ?: 0
        selected.clear()
        selected.addAll(reordered)
        applyFilter()
        // Selected apps lead the unfiltered list, so list position equals pin position.
        listView.setSelectionFromTop(reordered.indexOf(id), top)
    }

    private fun applyFilter() {
        val filtered = if (query.isEmpty()) {
            val byId = allEntries.associateBy { it.id }
            selected.mapNotNull { byId[it] } + allEntries.filterNot { selected.contains(it.id) }
        } else {
            allEntries.filter { entry ->
                entry.label.lowercase(Locale.ROOT).contains(query) ||
                    entry.packageName.lowercase(Locale.ROOT).contains(query) ||
                    entry.activityName.lowercase(Locale.ROOT).contains(query)
            }
        }
        adapter.items = filtered
        adapter.notifyDataSetChanged()
    }

    override fun onDestroy() {
        iconWorker.shutdownNow()
        repository.clearIconCache()
        super.onDestroy()
    }

    private inner class EntryAdapter : BaseAdapter() {
        var items: List<AppEntry> = emptyList()

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): AppEntry = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row: LinearLayout
            val labels: TextView
            val mark: TextView

            if (convertView is LinearLayout && convertView.tag is RowHolder) {
                row = convertView
                val holder = row.tag as RowHolder
                labels = holder.labels
                mark = holder.mark
            } else {
                row = LinearLayout(this@AppSelectionActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    minimumHeight = dp(72)
                }

                val icon = ImageView(this@AppSelectionActivity)
                row.addView(icon, LinearLayout.LayoutParams(dp(52), dp(52)))

                labels = TextView(this@AppSelectionActivity).apply {
                    setTextColor(Color.WHITE)
                    textSize = 16f
                    maxLines = 2
                    setPadding(dp(14), 0, dp(10), 0)
                }
                row.addView(
                    labels,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )

                mark = TextView(this@AppSelectionActivity).apply {
                    setTextColor(Color.WHITE)
                    textSize = 24f
                    gravity = Gravity.CENTER
                }
                row.addView(mark, LinearLayout.LayoutParams(dp(48), dp(48)))
                row.tag = RowHolder(icon, labels, mark)
            }

            val entry = getItem(position)
            bindIcon(row.tag as RowHolder, entry)
            val kind = if (entry.isTvApp) "TV" else "Mobile"
            labels.text = if (!entry.available) {
                getString(R.string.unavailable_pin, entry.packageName)
            } else entry.label + "\n" + kind + " · " + entry.packageName
            val pin = selected.indexOf(entry.id)
            mark.text = when {
                entry.id == movingId -> "↕"
                pin >= 0 -> (pin + 1).toString()
                else -> ""
            }
            row.setBackgroundColor(
                if (entry.id == movingId) Color.rgb(40, 60, 96) else Color.TRANSPARENT
            )

            return row
        }
    }

    private fun bindIcon(holder: RowHolder, entry: AppEntry) {
        val icon = holder.icon
        if (icon.tag == entry.id) return
        holder.pendingIcon?.let { iconWorker.remove(it) }
        holder.pendingIcon = null
        icon.setImageDrawable(null)
        icon.tag = entry.id
        if (!entry.available) return

        val size = dp(52)
        val task = Runnable {
            val drawable = repository.loadRoundedIcon(entry, size)
            runOnUiThread {
                if (!isDestroyed && icon.tag == entry.id) {
                    holder.pendingIcon = null
                    icon.setImageDrawable(drawable)
                }
            }
        }
        holder.pendingIcon = task
        iconWorker.execute(task)
    }

    private class RowHolder(
        val icon: ImageView,
        val labels: TextView,
        val mark: TextView
    ) {
        var pendingIcon: Runnable? = null
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density + 0.5f).toInt()
    }
}
