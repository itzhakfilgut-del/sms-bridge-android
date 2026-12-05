
package il.smsbridge.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telephony.SubscriptionManager
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.drawerlayout.widget.DrawerLayout
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.concurrent.thread
import org.json.JSONObject

/** Simple first-run setup. No server URL or manual SIM selection in the UI. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var senderInput: EditText
    private lateinit var connectButton: Button
    private var drawerLayout: DrawerLayout? = null
    private var connecting = false
    private var approvalChecking = false
    private var lastApproval = false
    private var visible = false
    private val pollHandler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            if (visible && BridgeStore.token(this@MainActivity).isNotBlank() && BridgeStore.consent(this@MainActivity)) checkApproval()
            if (visible) pollHandler.postDelayed(this, 12000)
        }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        pollHandler.removeCallbacks(poll)
        pollHandler.post(poll)
    }
    override fun onPause() {
        visible = false
        pollHandler.removeCallbacks(poll)
        super.onPause()
    }

    private fun consentDialog(onApproved: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("אישור לשליחת SMS מהסים")
            .setMessage("SMS Bridge תשלח באופן אוטומטי הודעות SMS מהסים שלך לנמענים שהוגדרו על ידי הקבוצה המאושרת. ההודעות מגיעות מהשרת, וייתכנו עלויות SMS לפי חבילת הסלולר שלך. החיבור מחייב אימות WhatsApp, ואפשר לבטל את ההרשאה בהגדרות. האפליקציה אינה קוראת הודעות SMS נכנסות. האם אתה מסכים לשליחה אוטומטית?")
            .setCancelable(false)
            .setPositiveButton("אני מאשר שליחת SMS") { _, _ ->
                BridgeStore.setConsent(this, true)
                refresh()
                onApproved()
            }
            .setNegativeButton("לא מאשר") { _, _ ->
                BridgeStore.setConsent(this, false)
                BridgeStore.setEnabled(this, false)
                refresh()
            }
            .show()
    }

    private fun checkApproval() {
        if (approvalChecking || !BridgeStore.consent(this)) return
        approvalChecking = true
        thread {
            val state = try {
                BridgeApi.get(this, "/device/status").optString("status", "pending")
            } catch (_: Exception) { "offline" }
            runOnUiThread {
                approvalChecking = false
                if (!::status.isInitialized || BridgeStore.token(this).isBlank() || !BridgeStore.consent(this)) return@runOnUiThread
                when (state) {
                    "approved" -> {
                        if (!BridgeStore.enabled(this) ||
                            checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED ||
                            SubscriptionManager.getDefaultSmsSubscriptionId() == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                            status.text = "האימות אושר — נדרשת השלמת הרשאות וסים"
                            details.text = "ודא הרשאת SMS, הסכמה וסִים ברירת מחדל"
                            return@runOnUiThread
                        }
                        status.text = "● מאושר ומוכן לשליחת SMS"
                        status.setTextColor(accent)
                        details.text = "מחובר למספר ${BridgeStore.sender(this)}\nאימות WhatsApp הושלם. השליחה האוטומטית פעילה"
                        if (!lastApproval) { lastApproval = true; BridgeWorker.enqueue(this) }
                    }
                    "pending" -> {
                        lastApproval = false
                        status.text = "ממתין לאימות WhatsApp"
                        status.setTextColor(ink)
                        details.text = "הגב להודעת האימות הפרטית ב-WhatsApp. המסך מתעדכן אוטומטית."
                    }
                    "revoked" -> {
                        lastApproval = false
                        BridgeStore.setEnabled(this, false)
                        status.text = "ההרשאה בוטלה בשרת"
                        details.text = "כדי להתחבר מחדש יש לבצע רישום חדש לאחר ניתוק החיבור."
                    }
                    else -> {
                        status.text = "בודק אישור בשרת..."
                        details.text = "אין כרגע חיבור לאימות. לא ניתן לקבוע שהמכשיר מאושר."
                    }
                }
            }
        }
    }

    private val ink = Color.rgb(19, 36, 57)
    private val muted = Color.rgb(101, 117, 137)
    private val accent = Color.rgb(29, 115, 108)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
        BridgeWorker.schedule(this)
        refresh()
        if (BridgeStore.token(this).isNotBlank()) {
            if (!BridgeStore.consent(this)) {
                consentDialog { requestSmsIfNeeded(); syncFirebaseAndJobs() }
            } else {
                requestSmsIfNeeded()
                syncFirebaseAndJobs()
            }
        }
    }

    private fun pill(bg: Int, radius: Float = 24f) = GradientDrawable().apply {
        setColor(bg)
        cornerRadius = radius * resources.displayMetrics.density
    }

    private fun text(
        value: String,
        size: Float,
        color: Int = ink,
        bold: Boolean = false
    ) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.RIGHT
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun render() {
        val bg = Color.rgb(246, 248, 250)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(22), dp(32), dp(22), dp(24))
            setBackgroundColor(bg)
        }

        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val menu = TextView(this).apply {
            text = "☰"
            textSize = 24f
            gravity = Gravity.CENTER
            contentDescription = "תפריט"
            background = pill(Color.WHITE)
            setOnClickListener { drawerLayout?.openDrawer(Gravity.START) }
        }

        top.addView(
            menu,
            LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                marginEnd = dp(12)
            }
        )

        heading.addView(text("SMS Bridge", 29f, ink, true))
        heading.addView(
            text("הטלפון שלך מחובר. ההודעות בדרך.", 13f, muted)
        )

        top.addView(
            heading,
            LinearLayout.LayoutParams(0, -2, 1f)
        )

        val settings = TextView(this).apply {
            text = "⚙"
            textSize = 24f
            gravity = Gravity.CENTER
            contentDescription = "הגדרות"
            background = pill(Color.WHITE)
            setOnClickListener { showSettings() }
        }

        top.addView(
            settings,
            LinearLayout.LayoutParams(dp(48), dp(48))
        )

        root.addView(top)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill(Color.WHITE, 22f)
            setPadding(dp(22), dp(28), dp(22), dp(28))
        }

        val cardLp = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(26)
        }

        status = text("בודק חיבור...", 23f, ink, true)
        details = text("", 14f, muted)

        val statusLp = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(12)
        }

        card.addView(status, statusLp)
        card.addView(details)
        root.addView(card, cardLp)

        val setup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        setup.addView(text("חיבור ראשוני", 18f, ink, true))

        val prompt = text(
            "מזינים את מספר ה־WhatsApp שממנו שולחים הודעות בקבוצה. עושים זאת פעם אחת בלבד.",
            14f,
            muted
        )

        setup.addView(
            prompt,
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(12)
            }
        )

        senderInput = EditText(this).apply {
            hint = "מספר WhatsApp, לדוגמה 0501234567"
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            textDirection = View.TEXT_DIRECTION_LTR
            setSingleLine(true)
            setPadding(dp(14), dp(16), dp(14), dp(16))
            background = pill(Color.WHITE, 14f)
        }

        setup.addView(
            senderInput,
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(18)
            }
        )

        connectButton = Button(this).apply {
            text = "חבר את הטלפון"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = pill(accent, 14f)
            setOnClickListener { register() }
        }

        setup.addView(
            connectButton,
            LinearLayout.LayoutParams(-1, dp(54)).apply {
                topMargin = dp(14)
            }
        )

        setup.tag = "setup"

        root.addView(
            setup,
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(26)
            }
        )

        root.addView(
            text(
                "שליחה אוטומטית מופעלת לאחר החיבור ואישור ההרשאה. אין צורך לפתוח את האפליקציה לכל הודעה.",
                13f,
                muted
            ),
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(24)
            }
        )

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }

        val drawer = DrawerLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        drawer.addView(scroll, DrawerLayout.LayoutParams(-1, -1))
        drawer.addView(
            buildDrawerPanel(),
            DrawerLayout.LayoutParams(dp(280), -1).apply {
                gravity = Gravity.START
            }
        )
        drawerLayout = drawer
        setContentView(drawer)

        refresh()
    }

    /** Side menu. Add new entries with menuItem(...). */
    private fun buildDrawerPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(40), dp(12), dp(16))
            isClickable = true
            elevation = dp(8).toFloat()
        }

        panel.addView(
            text("SMS Bridge", 22f, ink, true).apply {
                setPadding(dp(8), dp(8), dp(8), dp(20))
            }
        )

        panel.addView(menuItem("היסטוריית הודעות") {
            startActivity(Intent(this@MainActivity, HistoryActivity::class.java))
        })

        return panel
    }

    private fun menuItem(label: String, onClick: () -> Unit): View =
        TextView(this).apply {
            text = label
            textSize = 17f
            setTextColor(ink)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = pill(Color.rgb(240, 244, 247), 12f)
            setOnClickListener {
                drawerLayout?.closeDrawers()
                onClick()
            }
        }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val drawer = drawerLayout
        if (drawer != null && drawer.isDrawerOpen(Gravity.START)) {
            drawer.closeDrawers()
        } else {
            super.onBackPressed()
        }
    }

    private fun refresh() {
        if (!::status.isInitialized) return

        val linked = BridgeStore.token(this).isNotBlank()

        val permitted =
            checkSelfPermission(Manifest.permission.SEND_SMS) ==
                PackageManager.PERMISSION_GRANTED

        val hasSim =
            SubscriptionManager.getDefaultSmsSubscriptionId() !=
                SubscriptionManager.INVALID_SUBSCRIPTION_ID

        if (linked && permitted && hasSim && BridgeStore.consent(this)) {
            BridgeStore.setEnabled(this, true)
            status.text = "בודק אישור בשרת..."
            status.setTextColor(accent)
            details.text =
                "מחובר למספר ${BridgeStore.sender(this)}\nשליחה אוטומטית פעילה"

        } else if (linked) {
            BridgeStore.setEnabled(this, false)
            status.text = "נדרשת השלמת הגדרה"
            status.setTextColor(ink)

            details.text = if (!BridgeStore.consent(this)) {
                "יש לאשר במפורש את השליחה האוטומטית מהסים"
            } else if (!permitted) {
                "נדרשת הרשאת SMS"
            } else {
                "צריך להגדיר SIM ברירת מחדל להודעות במכשיר"
            }

        } else {
            status.text = "הטלפון עדיין לא מחובר"
            status.setTextColor(ink)
            details.text = "החיבור הראשוני קצר ופשוט"
        }

        val container =
            findViewById<View>(android.R.id.content) as?
                android.view.ViewGroup

        val setup = findByTag(container, "setup")

        setup?.visibility =
            if (linked) View.GONE else View.VISIBLE
    }

    private fun findByTag(
        group: android.view.ViewGroup?,
        tag: String
    ): View? {
        if (group == null) return null

        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)

            if (v.tag == tag) return v

            if (v is android.view.ViewGroup) {
                findByTag(v, tag)?.let { return it }
            }
        }

        return null
    }

    private fun requestSmsIfNeeded() {
        if (
            checkSelfPermission(Manifest.permission.SEND_SMS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            AlertDialog.Builder(this)
                .setTitle("הרשאת שליחת הודעות")
                .setMessage(
                    "כדי שהמערכת תוכל לשלוח מסרונים מהטלפון, Android יבקש ממך לאשר הרשאת SMS פעם אחת."
                )
                .setPositiveButton("המשך") { _, _ ->
                    requestPermissions(
                        arrayOf(Manifest.permission.SEND_SMS),
                        100
                    )
                }
                .setNegativeButton("לא עכשיו", null)
                .show()
        } else {
            requestNotificationsIfNeeded()
        }
    }

    /** Android 13+ needs a runtime permission before "message sent" notifications can appear. */
    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == 100) {
            refresh()

            if (BridgeStore.enabled(this)) {
                syncFirebaseAndJobs()
            }

            requestNotificationsIfNeeded()
        }
    }

    private fun normalizedSender(raw: String): String? {
        val digits = raw.filter { it.isDigit() }

        val n = when {
            digits.startsWith("9720") ->
                "972" + digits.drop(4)

            digits.startsWith("0") ->
                "972" + digits.drop(1)

            else -> digits
        }

        return if (n.matches(Regex("972[0-9]{8,10}"))) {
            n
        } else {
            null
        }
    }

    private fun register() {
        if (connecting) return
        if (!BridgeStore.consent(this)) {
            consentDialog { register() }
            return
        }

        val sender = normalizedSender(
            senderInput.text.toString()
        )

        if (sender == null) {
            Toast.makeText(
                this,
                "יש להזין מספר טלפון ישראלי תקין",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val base =
            BuildConfig.BRIDGE_SERVER_URL.trimEnd('/')

        if (
            !base.startsWith("https://") ||
            base.contains("YOUR_") ||
            base.contains("example")
        ) {
            status.text = "כתובת שרת הניסוי טרם הוגדרה בבנייה"
            return
        }

        connecting = true
        connectButton.isEnabled = false
        status.text = "מחבר את הטלפון..."

        thread {
            try {
                val data = BridgeApi.post(
                    base,
                    "/device/register",
                    JSONObject().put("sender", sender)
                )

                BridgeStore.savePair(
                    this,
                    base,
                    data.getString("token"),
                    data.getString("sender")
                )

                runOnUiThread {
                    connecting = false
                    connectButton.isEnabled = true
                    refresh()
                    checkApproval()

                    if (
                        checkSelfPermission(Manifest.permission.SEND_SMS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        requestSmsIfNeeded()
                    }
                }

                syncFirebaseAndJobs()

            } catch (e: Exception) {
                runOnUiThread {
                    connecting = false
                    connectButton.isEnabled = true

                    status.text = "לא הצלחנו להתחבר לשרת"

                    // Show the actual error instead of a generic message.
                    details.text =
                        "${e.javaClass.simpleName}: ${e.message ?: "Unknown error"}"
                }
            }
        }
    }

    private fun syncFirebaseAndJobs() {
        if (FirebaseApp.getApps(this).isNotEmpty()) {
            FirebaseMessaging.getInstance()
                .token
                .addOnSuccessListener { token ->
                    BridgeStore.setFcmToken(this, token)
                    BridgeWorker.enqueue(this)
                }
        }

        BridgeWorker.enqueue(this)
    }

    private fun testConnection() {
        Toast.makeText(
            this,
            "בודק חיבור לשרת...",
            Toast.LENGTH_SHORT
        ).show()

        thread {
            val result = StringBuilder()

            try {
                BridgeApi.authPost(
                    this,
                    "/device/heartbeat",
                    JSONObject()
                        .put("fcmToken", BridgeStore.fcmToken(this))
                        .put("enabled", BridgeStore.enabled(this))
                )

                result.append("Heartbeat: OK\n")

                try {
                    val response = BridgeApi.get(this, "/device/jobs")
                    val jobs = response.optJSONArray("jobs")

                    result.append("Jobs API: OK\n")
                    result.append("Pending jobs: ${jobs?.length() ?: 0}")

                } catch (e: Exception) {
                    result.append("Jobs API: FAILED\n")
                    result.append(
                        "${e.javaClass.simpleName}: ${e.message ?: "Unknown error"}"
                    )
                }

            } catch (e: Exception) {
                result.append("Heartbeat: FAILED\n")
                result.append(
                    "${e.javaClass.simpleName}: ${e.message ?: "Unknown error"}"
                )
            }

            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("תוצאות בדיקת החיבור")
                    .setMessage(result.toString())
                    .setPositiveButton("סגור", null)
                    .show()
            }
        }
    }

    private fun showSettings() {
        val items = arrayOf(
            "בדיקת חיבור",
            "ניתוק מכשיר"
        )

        AlertDialog.Builder(this)
            .setTitle("הגדרות")
            .setItems(items) { _, which ->

                if (which == 0) {
                    testConnection()

                } else {
                    AlertDialog.Builder(this)
                        .setTitle("ניתוק המכשיר?")
                        .setMessage(
                            "האפליקציה תבטל את ההרשאה גם בשרת. הפעולה דורשת חיבור לאינטרנט."
                        )
                        .setNegativeButton("ביטול", null)
                        .setPositiveButton("נתק") { _, _ ->
                            BridgeStore.setEnabled(this, false)
                            BridgeStore.setConsent(this, false)
                            thread {
                                try {
                                    BridgeApi.authPost(this, "/device/revoke", JSONObject())
                                    BridgeStore.clear(this)
                                    runOnUiThread { render(); refresh() }
                                } catch (_: Exception) {
                                    runOnUiThread {
                                        AlertDialog.Builder(this)
                                            .setTitle("הניתוק נעצר")
                                            .setMessage("השליחה בטלפון הושהתה. לא ניתן כרגע לבטל את ההרשאה בשרת; נסה שוב כשיש אינטרנט.")
                                            .setPositiveButton("סגור", null).show()
                                    }
                                }
                            }
                        }
                        .show()
                }
            }
            .setNegativeButton("סגור", null)
            .show()
    }
}
