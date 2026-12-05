package il.smsbridge.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * History of every "message sent" notification, from all devices in the group, newest first.
 * Pages of 30 are loaded from GET /device/notices as the list is scrolled.
 */
class HistoryActivity : Activity() {
    private data class Notice(val id: String, val senderName: String, val text: String, val createdAt: Long)

    private val items = ArrayList<Notice>()
    private lateinit var listView: ListView
    private lateinit var stateText: TextView
    private lateinit var adapter: NoticeAdapter

    private var loading = false
    private var hasMore = false
    private var errored = false
    private var paginationBlocked = false
    private var nextBefore: Long? = null
    private var nextBeforeId: String? = null

    private val ink = Color.rgb(19, 36, 57)
    private val muted = Color.rgb(101, 117, 137)
    private val bg = Color.rgb(246, 248, 250)
    private val timeFormat = SimpleDateFormat("d.M.yyyy HH:mm", Locale("he", "IL"))

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        load(reset = true)
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(bg)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(24), dp(8), dp(8))
        }
        val back = TextView(this).apply {
            text = "→"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(ink)
            contentDescription = "חזרה"
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = "היסטוריית הודעות"
            textSize = 20f
            setTextColor(ink)
            typeface = Typeface.DEFAULT_BOLD
        }
        val refresh = TextView(this).apply {
            text = "⟳"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(ink)
            contentDescription = "רענון"
            setOnClickListener { load(reset = true) }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(refresh, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(bar)

        stateText = TextView(this).apply {
            textSize = 15f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(24))
            setOnClickListener { if (errored) load(reset = true) }
        }
        root.addView(stateText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        adapter = NoticeAdapter()
        listView = ListView(this).apply {
            divider = ColorDrawable(Color.rgb(226, 232, 240))
            dividerHeight = 1
            visibility = View.GONE
            adapter = this@HistoryActivity.adapter
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
                override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) {
                    if (hasMore && !loading && !paginationBlocked && total > 0 && first + visible >= total - 3) {
                        load(reset = false)
                    }
                }
            })
        }
        root.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun showState(message: String) {
        stateText.text = message
        stateText.visibility = View.VISIBLE
        listView.visibility = View.GONE
    }

    private fun showList() {
        stateText.visibility = View.GONE
        listView.visibility = View.VISIBLE
    }

    private fun load(reset: Boolean) {
        if (loading) return
        if (BridgeStore.token(this).isBlank()) {
            showState("יש לחבר את הטלפון לפני שאפשר לראות היסטוריה")
            return
        }
        loading = true
        errored = false
        if (reset) {
            items.clear()
            adapter.notifyDataSetChanged()
            nextBefore = null
            nextBeforeId = null
            hasMore = false
            paginationBlocked = false
            showState("טוען...")
        }
        val before = nextBefore
        val beforeId = nextBeforeId

        thread {
            try {
                var path = "/device/notices?limit=30"
                if (before != null && beforeId != null) {
                    path += "&before=$before&beforeId=" + URLEncoder.encode(beforeId, "UTF-8")
                }
                val json = BridgeApi.get(this, path)
                val array = json.optJSONArray("notices")
                val page = ArrayList<Notice>()
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val o = array.getJSONObject(i)
                        page.add(Notice(
                            o.optString("id"),
                            o.optString("senderName"),
                            o.optString("text"),
                            o.optLong("createdAt")))
                    }
                }
                val more = json.optBoolean("hasMore", false)
                val cursor = if (json.isNull("nextBefore")) null else json.optLong("nextBefore")
                val cursorId = if (json.isNull("nextBeforeId")) null else json.optString("nextBeforeId")
                runOnUiThread {
                    loading = false
                    items.addAll(page)
                    hasMore = more && cursor != null && cursorId != null
                    nextBefore = cursor
                    nextBeforeId = cursorId
                    adapter.notifyDataSetChanged()
                    if (items.isEmpty()) showState("אין עדיין הודעות") else showList()
                }
            } catch (e: Exception) {
                val message = when {
                    e.message?.contains("HTTP 403") == true -> "המכשיר עדיין לא מאושר, לכן אי אפשר לראות היסטוריה"
                    e.message?.contains("HTTP 401") == true -> "החיבור לשרת פג. יש לנתק ולחבר את הטלפון מחדש"
                    else -> "לא הצלחנו לטעון את ההיסטוריה. בדוק חיבור לאינטרנט"
                }
                runOnUiThread {
                    loading = false
                    if (items.isEmpty()) {
                        errored = true
                        showState(message + "\nלחץ כאן לניסיון חוזר")
                    } else {
                        // Keep what is already shown; stop auto-loading until the user refreshes.
                        paginationBlocked = true
                        Toast.makeText(this, "לא ניתן לטעון עוד הודעות. רענן כדי לנסות שוב", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private inner class NoticeAdapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val n = items[position]
            val row = LinearLayout(this@HistoryActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setBackgroundColor(Color.WHITE)
                setPadding(dp(18), dp(14), dp(18), dp(14))
            }
            val head = LinearLayout(this@HistoryActivity).apply { orientation = LinearLayout.HORIZONTAL }
            // Sender name (bold) when known; otherwise only the time and the message are shown.
            val name = n.senderName.trim()
            val nameView = TextView(this@HistoryActivity).apply {
                text = name
                textSize = 16f
                setTextColor(ink)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.START
            }
            val timeView = TextView(this@HistoryActivity).apply {
                text = timeFormat.format(Date(n.createdAt))
                textSize = 12f
                setTextColor(muted)
                gravity = Gravity.END
            }
            head.addView(nameView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(timeView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (name.isEmpty()) nameView.visibility = View.INVISIBLE
            row.addView(head)
            val body = TextView(this@HistoryActivity).apply {
                text = n.text
                textSize = 15f
                setTextColor(ink)
                gravity = Gravity.START
                setPadding(0, dp(6), 0, 0)
            }
            row.addView(body)
            return row
        }
    }
}
