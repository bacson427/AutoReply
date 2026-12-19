package com.example.autoreply

import android.animation.LayoutTransition
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object AppLog {
    private val _logsFlow = MutableSharedFlow<Unit>(replay = 1)
    val logsFlow = _logsFlow.asSharedFlow()

    data class LogItem(
        val timestamp: Long,
        val date: String,
        val time: String,
        val pkg: String,
        val appName: String,
        val sender: String,
        val message: String,
        val status: String,
        val isReplied: Boolean,
        val reply: String
    )

    @Synchronized
    fun addLog(
        context: Context,
        pkg: String,
        appName: String,
        sender: String,
        message: String,
        status: String,
        isReplied: Boolean,
        reply: String = ""
    ) {
        val now = System.currentTimeMillis()
        val dateStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(now))
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))

        val obj = JSONObject().apply {
            put("ts", now)
            put("date", dateStr)
            put("time", timeStr)
            put("pkg", pkg)
            put("app", appName)
            put("sender", sender)
            put("msg", message)
            put("status", status)
            put("isReplied", isReplied)
            put("reply", reply)
        }

        val prefs = context.getSharedPreferences("AutoReplyLogsJson", Context.MODE_PRIVATE)
        val oldStr = prefs.getString("logs_json", "[]") ?: "[]"
        val list = mutableListOf<JSONObject>()

        val cutoff = now - 7 * 24 * 60 * 60 * 1000L

        try {
            val arr = JSONArray(oldStr)
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                if (item.optLong("ts", 0L) >= cutoff) {
                    list.add(item)
                }
            }
        } catch (e: Exception) {}

        list.add(obj)

        val newArr = JSONArray()
        list.forEach { newArr.put(it) }
        prefs.edit().putString("logs_json", newArr.toString()).apply()

        _logsFlow.tryEmit(Unit)
    }

    fun add(context: Context, icon: String, title: String, message: String) {
        val isReplied = icon.contains("🤖")
        val status = if (isReplied) "ĐÃ TRẢ LỜI" else if (icon.contains("🚫") || icon.contains("⚙️")) "KHÔNG TRẢ LỜI" else "LỆNH / HỆ THỐNG"
        addLog(context, "system", "System", title, message, status, isReplied)
    }

    @Synchronized
    fun getLogs(context: Context, filterPkg: String = "ALL"): List<LogItem> {
        val prefs = context.getSharedPreferences("AutoReplyLogsJson", Context.MODE_PRIVATE)
        val str = prefs.getString("logs_json", "[]") ?: "[]"
        val result = mutableListOf<LogItem>()
        val now = System.currentTimeMillis()
        val cutoff = now - 7 * 24 * 60 * 60 * 1000L

        try {
            val arr = JSONArray(str)
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val ts = item.optLong("ts", 0L)
                if (ts < cutoff) continue

                val pkg = item.optString("pkg", "")
                if (filterPkg != "ALL" && pkg != filterPkg) continue

                result.add(
                    LogItem(
                        timestamp = ts,
                        date = item.optString("date", ""),
                        time = item.optString("time", ""),
                        pkg = pkg,
                        appName = item.optString("app", "App"),
                        sender = item.optString("sender", ""),
                        message = item.optString("msg", ""),
                        status = item.optString("status", ""),
                        isReplied = item.optBoolean("isReplied", false),
                        reply = item.optString("reply", "")
                    )
                )
            }
        } catch (e: Exception) { e.printStackTrace() }

        return result.reversed()
    }

    fun load(context: Context): String {
        return getLogs(context).joinToString("\n\n") {
            "${it.date} ${it.time} [${it.appName}] ${it.sender}: ${it.message} (${it.status})"
        }
    }

    @Synchronized
    fun clear(context: Context) {
        context.getSharedPreferences("AutoReplyLogsJson", Context.MODE_PRIVATE).edit().remove("logs_json").apply()
        _logsFlow.tryEmit(Unit)
    }
}

@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode")
class MainActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var prefs: SharedPreferences

    private lateinit var switchMaster: Switch
    private lateinit var switchAI: Switch
    private lateinit var switchManualBusy: Switch
    private lateinit var cardMaster: LinearLayout
    private lateinit var cardAI: LinearLayout
    private lateinit var cardManual: LinearLayout

    private lateinit var editMyNames: EditText
    private lateinit var editBusyMsg: EditText
    private lateinit var editPrompt: EditText
    private lateinit var editYesName: EditText
    private lateinit var editNoName: EditText
    private lateinit var editMaxReplyCount: EditText

    private lateinit var rangesContainer: LinearLayout
    private lateinit var appsContainer: LinearLayout
    private lateinit var btnRow: LinearLayout
    private lateinit var btnNotif: Button
    private lateinit var btnBattery: Button
    private lateinit var tvVersionHeader: TextView
    private lateinit var btnUpdateHeader: Button

    // Shortener & Log UI Elements
    private lateinit var btnToggleShortLinks: Button
    private lateinit var shortLinksSection: LinearLayout
    private lateinit var shortLinksSearchRow: LinearLayout
    private lateinit var editSearchShortLink: EditText
    private lateinit var shortLinksListContainer: LinearLayout
    private var shortLinksExpanded = false

    private lateinit var btnAppFilterSelector: Button
    private lateinit var logListContainer: LinearLayout
    private var currentLogFilterPkg = "ALL"

    private var timeRanges = mutableListOf<JSONObject>()
    private var selectedApps = mutableSetOf<String>()

    // Cache danh sách link rút gọn (lưu vĩnh viễn trong SharedPreferences)
    data class CachedShortLink(
        val code: String,
        val url: String,
        val short: String,
        val clicks: Int,
        val created: Long
    )
    private val cachedShortLinks = mutableListOf<CachedShortLink>()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createGlassBg(
        colorHex: String,
        strokeHex: String = "#40FFFFFF",
        alpha: Float = 0.75f,
        radius: Float = 36f
    ): GradientDrawable {
        val baseColor = Color.parseColor(colorHex)
        val alphaColor = Color.argb(
            (alpha * 255).toInt(),
            Color.red(baseColor),
            Color.green(baseColor),
            Color.blue(baseColor)
        )
        val strokeColor = Color.parseColor(strokeHex)
        return GradientDrawable().apply {
            setColor(alphaColor)
            setStroke(3, strokeColor)
            cornerRadius = radius
        }
    }

    private fun createGlassGradient(
        startHex: String,
        endHex: String,
        radius: Float = 36f
    ): GradientDrawable {
        val startColor = Color.parseColor(startHex)
        val endColor = Color.parseColor(endHex)
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(startColor, endColor)
        ).apply {
            cornerRadius = radius
            setStroke(3, Color.parseColor("#60FFFFFF"))
        }
    }

    private fun createCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = createGlassBg("#111827", "#3B82F6", 0.75f, 36f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, 32) }
            elevation = 12f
        }
    }

    private fun createRoundBg(colorCode: String, radius: Float = 24f): GradientDrawable {
        return createGlassBg(colorCode, "#50FFFFFF", 0.85f, radius)
    }

    private fun createInputBg(colorCode: String = "#0F172A", strokeColor: String = "#38BDF8", radius: Float = 20f): GradientDrawable {
        return createGlassBg(colorCode, strokeColor, 0.75f, radius)
    }

    private fun styleEditText(editText: EditText, hintText: String = "", minLinesCount: Int = 1) {
        editText.apply {
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            if (hintText.isNotEmpty()) hint = hintText
            minLines = minLinesCount
            background = createInputBg("#0F172A", "#38BDF8", 20f)
            setPadding(32, 24, 32, 24)
        }
    }

    private fun updateCardTheme(card: LinearLayout, isOn: Boolean) {
        if (isOn) {
            card.background = createGlassBg("#064E3B", "#34D399", 0.8f, 36f)
        } else {
            card.background = createGlassBg("#111827", "#3B82F6", 0.75f, 36f)
        }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, key ->
        when (key) {
            "master_on" -> {
                val isOn = sharedPrefs.getBoolean("master_on", true)
                if (switchMaster.isChecked != isOn) switchMaster.isChecked = isOn
                if (::cardMaster.isInitialized) updateCardTheme(cardMaster, isOn)
            }
            "ai_on" -> {
                val isOn = sharedPrefs.getBoolean("ai_on", true)
                if (switchAI.isChecked != isOn) switchAI.isChecked = isOn
                if (::cardAI.isInitialized) updateCardTheme(cardAI, isOn)
            }
            "manual_busy_on" -> {
                val isOn = sharedPrefs.getBoolean("manual_busy_on", false)
                if (switchManualBusy.isChecked != isOn) switchManualBusy.isChecked = isOn
                if (::cardManual.isInitialized) updateCardTheme(cardManual, isOn)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)

        prefs = getSharedPreferences("AutoReplyPrefs", Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)

        prefs.edit()
            .putString("server_url", "https://autoreply-server.vercel.app")
            .remove("bot_secret")
            .apply()

        loadCachedShortLinks()

        loadRanges()
        selectedApps = prefs.getStringSet("allowed_apps", setOf("com.facebook.orca", "org.telegram.messenger", "com.discord", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"))?.toMutableSet() ?: mutableSetOf()

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#050811"))
        }

        val statusBarHeight = try {
            val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 80
        } catch (e: Exception) { 80 }

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, statusBarHeight + 20, 40, 30)
            background = createGlassBg("#0F172A", "#38BDF8", 0.85f, 0f)
            elevation = 16f
        }

        val logoView = ImageView(this).apply {
            setImageResource(R.mipmap.logo)
            layoutParams = LinearLayout.LayoutParams(110, 110).apply { setMargins(0, 0, 24, 0) }
            setOnClickListener {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://nguyenbacson.io.vn")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Không thể mở trang web!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val titleContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleView = TextView(this).apply {
            text = "AUTO REPLY"
            textSize = 15f
            setTextColor(Color.parseColor("#4CAF50"))
            paint.isFakeBoldText = true
        }

        val updatePrefs = getSharedPreferences("autoreply_update", Context.MODE_PRIVATE)
        var displayVersion = updatePrefs.getString("last_tag", "") ?: ""
        if (displayVersion.isEmpty()) {
            displayVersion = try { "v" + packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "v1.2" }
            updatePrefs.edit().putString("last_tag", displayVersion).apply()
        }

        tvVersionHeader = TextView(this).apply {
            text = displayVersion
            textSize = 12f
            setTextColor(Color.parseColor("#AAAAAA"))
            setPadding(0, 5, 0, 0)
            setOnClickListener { checkForUpdate(silent = false) }
        }

        titleContainer.addView(titleView)
        titleContainer.addView(tvVersionHeader)

        btnUpdateHeader = Button(this).apply {
            text = "CẬP NHẬT"
            background = createGlassGradient("#FF9800", "#F59E0B", 50f)
            setTextColor(Color.WHITE)
            textSize = 12f
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42))
            setPadding(30, 0, 30, 0)
            visibility = View.GONE
        }

        headerLayout.addView(logoView)
        headerLayout.addView(titleContainer)
        headerLayout.addView(btnUpdateHeader)

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 16, 16, 16)
            background = createGlassBg("#0F172A", "#38BDF8", 0.9f, 50f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(30, 20, 30, 10) }
        }

        var dX = 0f
        var dY = 0f
        var startX = 0f
        var startY = 0f

        tabBar.setOnTouchListener { v, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    dX = v.translationX - event.rawX
                    dY = v.translationY - event.rawY
                    false
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dist = Math.hypot((event.rawX - startX).toDouble(), (event.rawY - startY).toDouble())
                    if (dist > 15) {
                        v.translationX = event.rawX + dX
                        v.translationY = event.rawY + dY
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        val btnTab1 = Button(this).apply { text = "ĐIỀU KHIỂN"; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnTab2 = Button(this).apply { text = "CẤU HÌNH"; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        val btnTab3 = Button(this).apply { text = "NHẬT KÝ"; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }

        tabBar.addView(btnTab1)
        tabBar.addView(btnTab2)
        tabBar.addView(btnTab3)

        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // ==================== TAB 1: ĐIỀU KHIỂN ====================
        val scrollTab1 = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
        }
        val tab1Layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, dp(180))
            layoutTransition = LayoutTransition()
        }

        btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 40) }
        btnNotif = Button(this).apply {
            text = "Quyền Thông Báo"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, 0, 10, 0) }
            background = createGlassBg("#1E293B", "#38BDF8", 0.7f, 24f)
            setTextColor(Color.WHITE)
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        btnBattery = Button(this).apply {
            text = "Tắt Tối Ưu Pin"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(10, 0, 0, 0) }
            background = createGlassGradient("#DC2626", "#991B1B", 24f)
            setTextColor(Color.WHITE)
            setOnClickListener {
                try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:$packageName") }) }
                catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
        btnRow.addView(btnNotif)
        btnRow.addView(btnBattery)
        tab1Layout.addView(btnRow)

        cardMaster = createCard()
        switchMaster = Switch(this).apply {
            text = "ALL (Công tắc tổng)"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(30, 40, 30, 40)
            isChecked = prefs.getBoolean("master_on", true)
        }
        cardMaster.addView(switchMaster)
        tab1Layout.addView(cardMaster)
        updateCardTheme(cardMaster, switchMaster.isChecked)

        cardAI = createCard()
        switchAI = Switch(this).apply {
            text = "AI (Trả lời thông minh)"
            setTextColor(Color.parseColor("#BBBBBB")); textSize = 15f; setPadding(30, 40, 30, 40)
            isChecked = prefs.getBoolean("ai_on", true)
        }
        cardAI.addView(switchAI)
        tab1Layout.addView(cardAI)
        updateCardTheme(cardAI, switchAI.isChecked)

        cardManual = createCard()
        val rowManualAndLimit = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        switchManualBusy = Switch(this).apply {
            text = "CHATBOT"
            setTextColor(Color.parseColor("#FF9800")); textSize = 15f; paint.isFakeBoldText = true
            isChecked = prefs.getBoolean("manual_busy_on", false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvMaxLabel = TextView(this).apply {
            text = "Rep tối đa:"
            setTextColor(Color.parseColor("#94A3B8")); textSize = 12f; setPadding(dp(8), 0, dp(6), 0)
        }
        editMaxReplyCount = EditText(this).apply {
            setText(prefs.getString("max_reply_count", "1"))
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(3))
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            hint = "1"
            paint.isFakeBoldText = true
            maxLines = 1
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = createInputBg("#1E293B", "#38BDF8", 12f)
            layoutParams = LinearLayout.LayoutParams(dp(82), dp(48))
            setPadding(dp(6), 0, dp(6), 0)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    val value = s?.toString()?.trim().orEmpty()
                    prefs.edit().putString("max_reply_count", value).apply()
                }
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            })
        }

        rowManualAndLimit.addView(switchManualBusy)
        rowManualAndLimit.addView(tvMaxLabel)
        rowManualAndLimit.addView(editMaxReplyCount)
        cardManual.addView(rowManualAndLimit)
        tab1Layout.addView(cardManual)
        updateCardTheme(cardManual, switchManualBusy.isChecked)

        switchMaster.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("master_on", isChecked).apply()
            updateCardTheme(cardMaster, isChecked)
            if (!isChecked) {
                switchAI.isChecked = false
                switchManualBusy.isChecked = false
            } else if (!switchAI.isChecked && !switchManualBusy.isChecked) {
                switchAI.isChecked = true
            }
        }

        switchAI.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("ai_on", isChecked).apply()
            updateCardTheme(cardAI, isChecked)
            if (isChecked) {
                switchMaster.isChecked = true
                switchManualBusy.isChecked = false
            } else if (!switchManualBusy.isChecked) {
                switchMaster.isChecked = false
            }
        }

        switchManualBusy.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("manual_busy_on", isChecked).apply()
            updateCardTheme(cardManual, isChecked)
            if (isChecked) {
                prefs.edit().putLong("manual_busy_time", System.currentTimeMillis()).apply()
            }
            if (::rangesContainer.isInitialized) {
                rangesContainer.alpha = if (isChecked) 0.3f else 1.0f
            }
            if (isChecked) {
                switchMaster.isChecked = true
                switchAI.isChecked = false
            } else if (!switchAI.isChecked) {
                switchMaster.isChecked = false
            }
        }

        // ==================== RÚT GỌN LINK ====================
        val cardShortener = createCard()

        val shortenerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 30, 40, 20)
        }
        val tvShortenerTitle = TextView(this).apply {
            text = "🔗 RÚT GỌN LINK (URL Shortener)"
            setTextColor(Color.WHITE); textSize = 15f; paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnAdminKey = Button(this).apply {
            text = "🔑 KEY"
            background = createGlassBg("#334155", "#475569", 0.7f, 20f)
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
            isAllCaps = false
            paint.isFakeBoldText = true
            setPadding(20, 0, 20, 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
            setOnClickListener { showAdminKeyDialog() }
        }
        shortenerHeader.addView(tvShortenerTitle)
        shortenerHeader.addView(btnAdminKey)
        cardShortener.addView(shortenerHeader)

        val editLongUrl = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 15) }
        }
        styleEditText(editLongUrl, "Nhập URL hoặc số điện thoại / chữ", 1)
        cardShortener.addView(editLongUrl)

        val rowCustomCode = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 0, 40, 20)
        }
        val editCustomCode = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, 0, 10, 0) }
        }
        styleEditText(editCustomCode, "Mã 6-8 ký tự a-z, 0-9 (để trống tự tạo)", 1)

        var selectedExpireMs: Long? = null
        val btnExpirePicker = Button(this).apply {
            text = "⏰ Hết hạn"
            background = createGlassBg("#1E293B", "#334155", 0.8f, 20f)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48))
            setOnClickListener {
                showDatePicker { selectedMs ->
                    selectedExpireMs = selectedMs
                    val dateStr = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(selectedMs))
                    text = "⏰ $dateStr"
                    setTextColor(Color.parseColor("#FBBF24"))
                }
            }
        }
        rowCustomCode.addView(editCustomCode)
        rowCustomCode.addView(btnExpirePicker)
        cardShortener.addView(rowCustomCode)

        val btnCreateShortLink = Button(this).apply {
            text = "⚡ TẠO LINK RÚT GỌN"
            background = createGlassGradient("#0284C7", "#00F2FE", 24f)
            setTextColor(Color.WHITE)
            textSize = 14f
            isAllCaps = false
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { setMargins(40, 0, 40, 15) }
            setOnClickListener {
                val url = editLongUrl.text.toString().trim()
                var code = editCustomCode.text.toString().trim().lowercase()
                if (url.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Vui lòng nhập URL hoặc nội dung!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                // Nếu không phải link http/https -> tự nhận diện là số/chữ -> mở hộp thoại QR + mã vạch luôn
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    showShortLinkResultDialog("direct", url, url, 0)
                    return@setOnClickListener
                }

                if (code.isEmpty()) {
                    code = generateAutoShortCode()
                    editCustomCode.setText(code)
                } else if (!code.matches(Regex("^[a-z0-9]{6,8}$"))) {
                    Toast.makeText(this@MainActivity, "Mã tùy chọn phải từ 6-8 ký tự a-z, 0-9!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                Toast.makeText(this@MainActivity, "Đang tạo link...", Toast.LENGTH_SHORT).show()
                scope.launch(Dispatchers.IO) {
                    val res = UrlShortenerManager.shortenUrl(this@MainActivity, url, code, selectedExpireMs)
                    withContext(Dispatchers.Main) {
                        res.onSuccess { linkItem ->
                            // Lưu cache vĩnh viễn ngay khi tạo thành công
                            upsertCachedShortLink(
                                CachedShortLink(
                                    code = linkItem.code,
                                    url = linkItem.url,
                                    short = linkItem.short,
                                    clicks = linkItem.clicks,
                                    created = System.currentTimeMillis()
                                )
                            )

                            editLongUrl.text.clear()
                            editCustomCode.text.clear()
                            selectedExpireMs = null
                            btnExpirePicker.text = "⏰ Hết hạn"
                            btnExpirePicker.setTextColor(Color.parseColor("#94A3B8"))

                            showShortLinkResultDialog(linkItem)
                            if (shortLinksExpanded) loadShortLinksList() else updateToggleShortLinksLabel()
                        }.onFailure { err ->
                            if (err.message?.contains("401") == true || err.message?.contains("NO_KEY") == true) {
                                Toast.makeText(this@MainActivity, "Chưa cài Admin Key hoặc Sai Key (401)!", Toast.LENGTH_SHORT).show()
                                showAdminKeyDialog()
                            } else {
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("Không tạo được link rút gọn")
                                    .setMessage("${err.message ?: "Lỗi server"}\n\nBạn có muốn tạo QR / mã vạch trực tiếp từ nội dung này không?")
                                    .setPositiveButton("TẠO QR / MÃ VẠCH") { _, _ ->
                                        showShortLinkResultDialog("direct", url, url, 0)
                                    }
                                    .setNegativeButton("ĐÓNG", null)
                                    .show()
                            }
                        }
                    }
                }
            }
        }
        cardShortener.addView(btnCreateShortLink)

        val btnCreateQrDirect = Button(this).apply {
            text = "📱 TẠO QR / MÃ VẠCH TRỰC TIẾP"
            background = createGlassBg("#1E293B", "#38BDF8", 0.8f, 24f)
            setTextColor(Color.WHITE)
            textSize = 12f
            isAllCaps = false
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { setMargins(40, 0, 40, 20) }
            setOnClickListener {
                val url = editLongUrl.text.toString().trim()
                val code = editCustomCode.text.toString().trim()
                val target = when {
                    url.isNotEmpty() -> url
                    code.isNotEmpty() -> code
                    else -> {
                        Toast.makeText(this@MainActivity, "Nhập URL hoặc số điện thoại/chữ trước!", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                }
                showShortLinkResultDialog("direct", target, target, 0)
            }
        }
        cardShortener.addView(btnCreateQrDirect)

        // Nút ẩn/hiện danh sách link rút gọn
        btnToggleShortLinks = Button(this).apply {
            text = "📋 DANH SÁCH LINK RÚT GỌN (${cachedShortLinks.size}) ▼"
            background = createGlassBg("#1E293B", "#38BDF8", 0.7f, 20f)
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            isAllCaps = false
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { setMargins(40, 0, 40, 15) }
            setOnClickListener {
                shortLinksExpanded = !shortLinksExpanded
                if (shortLinksExpanded) {
                    shortLinksSection.visibility = View.VISIBLE
                    btnToggleShortLinks.text = "📋 DANH SÁCH LINK RÚT GỌN (${cachedShortLinks.size}) ▲"
                    loadShortLinksList()
                } else {
                    shortLinksSection.visibility = View.GONE
                    btnToggleShortLinks.text = "📋 DANH SÁCH LINK RÚT GỌN (${cachedShortLinks.size}) ▼"
                }
            }
        }
        cardShortener.addView(btnToggleShortLinks)

        // Phần danh sách + tìm kiếm (ẩn mặc định)
        shortLinksSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(40, 0, 40, 20)
        }

        shortLinksSearchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, 12) }
        }

        editSearchShortLink = EditText(this).apply {
            hint = "🔍 Tìm mã hoặc URL..."
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            isSingleLine = true
            background = createInputBg("#0F172A", "#334155", 16f)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    renderShortLinksList(s?.toString()?.trim().orEmpty())
                }
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            })
        }
        shortLinksSearchRow.addView(editSearchShortLink)
        shortLinksSection.addView(shortLinksSearchRow)

        shortLinksListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        shortLinksSection.addView(shortLinksListContainer)

        cardShortener.addView(shortLinksSection)
        tab1Layout.addView(cardShortener)

        // Hiển thị cache ban đầu nếu có (nhưng vẫn ẩn section)
        updateToggleShortLinksLabel()

        val cardRemoteCommands = createCard()
        val commandsHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 30, 40, 30)
            isClickable = true
        }

        val tvCommandsTitle = TextView(this).apply {
            text = "🛠️ LỆNH TỪ XA (Bấm để xem danh sách)"
            setTextColor(Color.WHITE); textSize = 15f; paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvCommandsArrow = TextView(this).apply {
            text = "▶"
            setTextColor(Color.parseColor("#38BDF8")); textSize = 16f
        }

        commandsHeader.addView(tvCommandsTitle)
        commandsHeader.addView(tvCommandsArrow)

        val tvCommandsList = TextView(this).apply {
            text = """
• Bật / Tắt : Bật/Tắt công tắc tổng (ALL)
• Bật AI / Tắt AI : Bật/Tắt AI tự động rep
• Bật Bot / Tắt Bot : Bật/Tắt Chatbot báo bận
• Kiem_tra / Status : Báo cáo trạng thái hệ thống
• Bot: <nội dung> : Đổi nội dung tin nhắn Chatbot
• AI: <prompt> : Đổi prompt tính cách AI
• MAX: <số lần> : Đổi số lần rep tối đa cho 1 người
• Yes: <tên> : Chỉ rep người có tên (Yes: để xóa)
• No: <tên> : Chặn không rep người có tên (No: để xóa)
• My: <tên> : Cập nhật tên nhận diện của bạn
• Son / Help : Xem danh sách lệnh
            """.trimIndent()
            setTextColor(Color.parseColor("#B0BEC5"))
            textSize = 12f
            setPadding(40, 0, 40, 30)
            setLineSpacing(8f, 1f)
            visibility = View.GONE
        }

        commandsHeader.setOnClickListener {
            if (tvCommandsList.visibility == View.VISIBLE) {
                tvCommandsList.visibility = View.GONE
                tvCommandsArrow.text = "▶"
            } else {
                tvCommandsList.visibility = View.VISIBLE
                tvCommandsArrow.text = "▼"
            }
        }

        cardRemoteCommands.addView(commandsHeader)
        cardRemoteCommands.addView(tvCommandsList)
        tab1Layout.addView(cardRemoteCommands)

        scrollTab1.addView(tab1Layout)

        // ==================== TAB 2: CẤU HÌNH ====================
        val scrollTab2 = ScrollView(this).apply {
            visibility = View.GONE
            clipToPadding = false
            isFillViewport = true
        }
        val tab2Layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, dp(220))
            layoutTransition = LayoutTransition()
        }

        val cardMyNames = createCard()
        cardMyNames.addView(TextView(this).apply {
            text = "👤 MY:"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        editMyNames = EditText(this).apply {
            setText(prefs.getString("my_names", "You, Admin, Owner"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editMyNames, "Tên 1, Tên 2, ...", 1)
        cardMyNames.addView(editMyNames)
        tab2Layout.addView(cardMyNames)

        val cardApp = createCard()
        val appHeaderLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(40, 30, 40, 10); gravity = Gravity.CENTER_VERTICAL }
        appHeaderLayout.addView(TextView(this).apply { text = "📱 ỨNG DỤNG HỖ TRỢ:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        appHeaderLayout.addView(Button(this).apply { text = "+ THÊM"; background = createGlassGradient("#0284C7", "#00F2FE", 20f); setTextColor(Color.WHITE); textSize = 12f; isAllCaps = false; setPadding(20, 0, 20, 0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)); setOnClickListener { showAddAppDialog() } })
        cardApp.addView(appHeaderLayout)
        appsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 30); layoutTransition = LayoutTransition() }
        cardApp.addView(appsContainer)
        tab2Layout.addView(cardApp)
        renderApps()

        val cardYesName = createCard()
        cardYesName.addView(TextView(this).apply {
            text = "👤 YES_NAME:"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        editYesName = EditText(this).apply {
            setText(prefs.getString("yes_name", ""))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editYesName, "Tên 1, Tên 2", 2)
        cardYesName.addView(editYesName)
        tab2Layout.addView(cardYesName)

        val cardNoName = createCard()
        cardNoName.addView(TextView(this).apply {
            text = "🚫 NO_NAME:"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        editNoName = EditText(this).apply {
            setText(prefs.getString("no_name", ""))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editNoName, "Spam, Quảng Cáo", 2)
        cardNoName.addView(editNoName)
        tab2Layout.addView(cardNoName)

        val cardTime = createCard()
        val timeHeaderLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(40, 30, 40, 10); gravity = Gravity.CENTER_VERTICAL }
        timeHeaderLayout.addView(TextView(this).apply { text = "⏰ HẸN GIỜ BẬN TỰ ĐỘNG:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        timeHeaderLayout.addView(Button(this).apply { text = "+ THÊM"; background = createGlassGradient("#059669", "#34D399", 20f); setTextColor(Color.WHITE); textSize = 12f; isAllCaps = false; setPadding(20, 0, 20, 0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)); setOnClickListener { timeRanges.add(JSONObject().put("sh", 0).put("sm", 0).put("eh", 0).put("em", 0)); renderTimeRanges() } })
        cardTime.addView(timeHeaderLayout)
        rangesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 30); layoutTransition = LayoutTransition(); alpha = if (switchManualBusy.isChecked) 0.3f else 1.0f }
        cardTime.addView(rangesContainer)
        tab2Layout.addView(cardTime)
        renderTimeRanges()

        val defaultBusyMsg = "Xin lỗi, hiện tại tôi đang bận chưa thể trả lời ngay. Tôi sẽ phản hồi lại sau!\n\n(Tin nhắn trả lời tự động)"
        val cardMsg = createCard()
        cardMsg.addView(TextView(this).apply { text = "📝 CHATBOT:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10) })
        editBusyMsg = EditText(this).apply {
            setText(prefs.getString("busy_msg", defaultBusyMsg))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editBusyMsg, "", 3)
        cardMsg.addView(editBusyMsg)
        tab2Layout.addView(cardMsg)

        val cardPrompt = createCard()
        cardPrompt.addView(TextView(this).apply {
            text = "🧠 AI PROMPT:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        val defaultPrompt = "Bạn là trợ lý AI thông minh, thân thiện. Trả lời bằng tiếng Việt, cực kỳ ngắn gọn (1 câu), tự nhiên và lịch sự. Không dùng markdown."
        editPrompt = EditText(this).apply {
            setText(prefs.getString("ai_prompt", defaultPrompt))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editPrompt, "", 4)
        cardPrompt.addView(editPrompt)
        tab2Layout.addView(cardPrompt)

        tab2Layout.addView(Button(this).apply {
            text = "✨ LƯU TOÀN BỘ CẤU HÌNH"
            background = createGlassGradient("#2563EB", "#7C3AED", 100f)
            setTextColor(Color.WHITE)
            textSize = 16f
            isAllCaps = false
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { setMargins(0, 20, 0, 40) }
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("Xác nhận").setMessage("Lưu toàn bộ thay đổi cấu hình?").setPositiveButton("LƯU") { _, _ ->
                    prefs.edit()
                        .putString("my_names", editMyNames.text.toString().trim())
                        .putString("busy_msg", editBusyMsg.text.toString())
                        .putString("ai_prompt", editPrompt.text.toString())
                        .putString("yes_name", editYesName.text.toString())
                        .putString("no_name", editNoName.text.toString())
                        .putString("max_reply_count", editMaxReplyCount.text.toString().trim())
                        .apply()
                    saveRanges()

                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                    currentFocus?.let { view -> imm.hideSoftInputFromWindow(view.windowToken, 0); view.clearFocus() }

                    Toast.makeText(this@MainActivity, "✅ Đã lưu toàn bộ cấu hình thành công!", Toast.LENGTH_SHORT).show()
                }.setNegativeButton("HỦY", null).show()
            }
        })
        scrollTab2.addView(tab2Layout)

        // ==================== TAB 3: NHẬT KÝ ====================
        val scrollTab3 = ScrollView(this).apply {
            visibility = View.GONE
            clipToPadding = false
            isFillViewport = true
        }
        val tab3Layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, dp(140))
        }

        btnAppFilterSelector = Button(this).apply {
            text = "📱 Lọc ứng dụng: Tất cả (ALL)  ▼"
            textSize = 13f
            isAllCaps = false
            paint.isFakeBoldText = true
            background = createGlassGradient("#0284C7", "#00F2FE", 24f)
            setTextColor(Color.WHITE)
            setPadding(40, 0, 40, 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { setMargins(0, 0, 0, 20) }
            setOnClickListener { showAppFilterDialog() }
        }
        tab3Layout.addView(btnAppFilterSelector)

        val logActionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 30)
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnClearLog = Button(this).apply {
            text = "🗑️ XÓA NHẬT KÝ (7 NGÀY)"
            background = createGlassGradient("#DC2626", "#991B1B", 20f)
            setTextColor(Color.WHITE)
            textSize = 12f
            isAllCaps = false
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(0, 0, 10, 0) }
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Xác nhận xóa")
                    .setMessage("Bạn có chắc chắn muốn xóa toàn bộ nhật ký không?")
                    .setPositiveButton("XÓA") { _, _ ->
                        AppLog.clear(this@MainActivity)
                        renderLogs(this@MainActivity)
                        Toast.makeText(this@MainActivity, "Đã xóa sạch nhật ký!", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("HỦY", null)
                    .show()
            }
        }
        val btnCopyLog = Button(this).apply {
            text = "📋 SAO CHÉP"
            background = createGlassGradient("#0284C7", "#0369A1", 20f)
            setTextColor(Color.WHITE)
            textSize = 12f
            isAllCaps = false
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(10, 0, 0, 0) }
            setOnClickListener {
                val fullLogs = AppLog.load(this@MainActivity)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("AutoReply Logs", fullLogs))
                Toast.makeText(this@MainActivity, "📋 Đã sao chép toàn bộ nhật ký!", Toast.LENGTH_SHORT).show()
            }
        }
        logActionBar.addView(btnClearLog)
        logActionBar.addView(btnCopyLog)
        tab3Layout.addView(logActionBar)

        logListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutTransition = LayoutTransition()
        }
        tab3Layout.addView(logListContainer)
        scrollTab3.addView(tab3Layout)

        renderLogs(this)

        fun updateTabStyles(selectedBtn: Button) {
            btnTab1.background = createGlassBg("#1E293B", "#334155", 0.4f, 50f); btnTab1.setTextColor(Color.parseColor("#94A3B8"))
            btnTab2.background = createGlassBg("#1E293B", "#334155", 0.4f, 50f); btnTab2.setTextColor(Color.parseColor("#94A3B8"))
            btnTab3.background = createGlassBg("#1E293B", "#334155", 0.4f, 50f); btnTab3.setTextColor(Color.parseColor("#94A3B8"))

            selectedBtn.background = createGlassGradient("#2563EB", "#00F2FE", 50f)
            selectedBtn.setTextColor(Color.WHITE)
        }
        updateTabStyles(btnTab1)

        btnTab1.setOnClickListener {
            updateTabStyles(btnTab1)
            scrollTab1.visibility = View.VISIBLE
            scrollTab2.visibility = View.GONE
            scrollTab3.visibility = View.GONE
            scrollTab1.post { scrollTab1.scrollTo(0, 0) }
        }
        btnTab2.setOnClickListener {
            updateTabStyles(btnTab2)
            scrollTab1.visibility = View.GONE
            scrollTab2.visibility = View.VISIBLE
            scrollTab3.visibility = View.GONE
            scrollTab2.post { scrollTab2.scrollTo(0, 0) }
        }
        btnTab3.setOnClickListener {
            updateTabStyles(btnTab3)
            scrollTab1.visibility = View.GONE
            scrollTab2.visibility = View.GONE
            scrollTab3.visibility = View.VISIBLE
            renderLogs(this@MainActivity)
            scrollTab3.post { scrollTab3.fullScroll(ScrollView.FOCUS_UP) }
        }

        contentFrame.addView(scrollTab1)
        contentFrame.addView(scrollTab2)
        contentFrame.addView(scrollTab3)

        rootLayout.addView(headerLayout)
        rootLayout.addView(tabBar)
        rootLayout.addView(contentFrame)
        setContentView(rootLayout)

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            headerLayout.setPadding(dp(16), sys.top + dp(8), dp(16), dp(12))
            val bottom = maxOf(sys.bottom, ime.bottom)
            v.setPadding(0, 0, 0, bottom)
            if (ime.bottom > 0) {
                val focused = currentFocus
                if (focused is EditText) {
                    val targetScroll = when {
                        scrollTab1.visibility == View.VISIBLE -> scrollTab1
                        scrollTab2.visibility == View.VISIBLE -> scrollTab2
                        scrollTab3.visibility == View.VISIBLE -> scrollTab3
                        else -> null
                    }
                    targetScroll?.let { scroll ->
                        scroll.post {
                            val rect = Rect()
                            focused.getDrawingRect(rect)
                            rect.top -= dp(120)
                            scroll.requestChildRectangleOnScreen(focused, rect, true)
                        }
                    }
                }
            }
            insets
        }
        ViewCompat.requestApplyInsets(rootLayout)

        scope.launch {
            AppLog.logsFlow.collect {
                renderLogs(this@MainActivity)
            }
        }

        checkForUpdate(silent = true)
        checkPermissions()
    }

    private fun isLinkText(text: String): Boolean {
        val t = text.trim().lowercase(Locale.getDefault())
        if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("www.")) return true
        if (t.contains("://")) return true
        return Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+(/.*)?$", RegexOption.IGNORE_CASE).matches(t)
    }

    private fun formatCreatedTime(createdMs: Long): String {
        if (createdMs <= 0L) return ""
        return SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.getDefault()).format(Date(createdMs))
    }

    private fun loadCachedShortLinks() {
        cachedShortLinks.clear()
        val raw = prefs.getString("short_links_cache", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                cachedShortLinks.add(
                    CachedShortLink(
                        code = o.optString("code", ""),
                        url = o.optString("url", ""),
                        short = o.optString("short", ""),
                        clicks = o.optInt("clicks", 0),
                        created = o.optLong("created", 0L)
                    )
                )
            }
        } catch (e: Exception) { e.printStackTrace() }
    }

    private fun saveCachedShortLinks() {
        val arr = JSONArray()
        for (item in cachedShortLinks) {
            arr.put(JSONObject().apply {
                put("code", item.code)
                put("url", item.url)
                put("short", item.short)
                put("clicks", item.clicks)
                put("created", item.created)
            })
        }
        prefs.edit().putString("short_links_cache", arr.toString()).apply()
    }

    private fun upsertCachedShortLink(item: CachedShortLink) {
        val idx = cachedShortLinks.indexOfFirst { it.code == item.code }
        if (idx >= 0) {
            val old = cachedShortLinks[idx]
            cachedShortLinks[idx] = item.copy(
                created = if (item.created > 0L) item.created else old.created
            )
        } else {
            cachedShortLinks.add(0, item)
        }
        cachedShortLinks.sortByDescending { it.created }
        saveCachedShortLinks()
        updateToggleShortLinksLabel()
    }

    private fun extractCreatedFromShortLink(link: UrlShortenerManager.ShortLink): Long {
        return try {
            val f = link.javaClass.getDeclaredField("created")
            f.isAccessible = true
            (f.get(link) as? Number)?.toLong() ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun updateToggleShortLinksLabel() {
        if (::btnToggleShortLinks.isInitialized) {
            val arrow = if (shortLinksExpanded) "▲" else "▼"
            btnToggleShortLinks.text = "📋 DANH SÁCH LINK RÚT GỌN (${cachedShortLinks.size}) $arrow"
        }
    }

    private fun renderShortLinksList(query: String = editSearchShortLink.text?.toString()?.trim().orEmpty()) {
        if (!::shortLinksListContainer.isInitialized) return
        shortLinksListContainer.removeAllViews()

        val q = query.lowercase(Locale.getDefault())
        val filtered = cachedShortLinks.filter {
            q.isEmpty() || it.code.lowercase(Locale.getDefault()).contains(q) ||
                    it.url.lowercase(Locale.getDefault()).contains(q) ||
                    it.short.lowercase(Locale.getDefault()).contains(q)
        }

        if (filtered.isEmpty()) {
            shortLinksListContainer.addView(TextView(this).apply {
                text = if (q.isEmpty()) "(Chưa có link rút gọn nào)" else "(Không tìm thấy link khớp '$query')"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(0, 15, 0, 15)
            })
            return
        }

        for (link in filtered) {
            val rowCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = createGlassBg("#0F172A", "#1E293B", 0.7f, 18f)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, dp(10)) }
                isClickable = true
                setOnClickListener {
                    showShortLinkResultDialog(link.code, link.url, link.short, link.clicks)
                }
            }

            // Dòng trên: /mã - HH:mm dd/MM/yyyy (nhỏ gọn) + clicks
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val tvCode = TextView(this).apply {
                text = "/${link.code}"
                setTextColor(Color.WHITE)
                textSize = 13f
                paint.isFakeBoldText = true
            }
            topRow.addView(tvCode)

            val createdStr = formatCreatedTime(link.created)
            if (createdStr.isNotEmpty()) {
                val tvCreated = TextView(this).apply {
                    text = "  -  $createdStr"
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 10f
                }
                topRow.addView(tvCreated)
            }

            val spacer = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            }
            topRow.addView(spacer)

            val tvClicks = TextView(this).apply {
                text = "👁️ ${link.clicks}"
                setTextColor(Color.parseColor("#FBBF24"))
                textSize = 10f
            }
            topRow.addView(tvClicks)
            rowCard.addView(topRow)

            // Dòng URL gốc
            val tvUrl = TextView(this).apply {
                text = link.url
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, dp(8))
            }
            rowCard.addView(tvUrl)

            // Hàng nút Copy / Sửa / Xóa (sửa lỗi cắt chữ)
            val actRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val btnHeight = dp(34)
            val btnCopyItem = Button(this@MainActivity).apply {
                text = "📋 Copy"
                background = createGlassBg("#1E293B", "#334155", 0.6f, 12f)
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 11f
                isAllCaps = false
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, btnHeight, 1f).apply { setMargins(0, 0, dp(6), 0) }
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Short Link", link.short))
                    Toast.makeText(this@MainActivity, "Đã sao chép!", Toast.LENGTH_SHORT).show()
                }
            }
            val btnEditItem = Button(this@MainActivity).apply {
                text = "✏️ Sửa"
                background = createGlassBg("#1E293B", "#334155", 0.6f, 12f)
                setTextColor(Color.parseColor("#FBBF24"))
                textSize = 11f
                isAllCaps = false
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, btnHeight, 1f).apply { setMargins(0, 0, dp(6), 0) }
                setOnClickListener { showEditLinkDialog(link) }
            }
            val btnDelItem = Button(this@MainActivity).apply {
                text = "🗑️ Xóa"
                background = createGlassBg("#3B1824", "#EF4444", 0.7f, 12f)
                setTextColor(Color.WHITE)
                textSize = 11f
                isAllCaps = false
                paint.isFakeBoldText = true
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, btnHeight, 1f)
                setOnClickListener { showDeleteLinkConfirmDialog(link) }
            }
            actRow.addView(btnCopyItem)
            actRow.addView(btnEditItem)
            actRow.addView(btnDelItem)
            rowCard.addView(actRow)

            shortLinksListContainer.addView(rowCard)
        }
    }

    private fun loadShortLinksList() {
        if (!::shortLinksListContainer.isInitialized) return
        // Hiển thị cache ngay lập tức
        renderShortLinksList()

        scope.launch(Dispatchers.IO) {
            val res = UrlShortenerManager.getLinks(this@MainActivity)
            withContext(Dispatchers.Main) {
                res.onSuccess { links ->
                    // Cập nhật cache từ server (giữ lại created nếu server có, hoặc lấy từ cache cũ)
                    val oldMap = cachedShortLinks.associateBy { it.code }
                    val newList = mutableListOf<CachedShortLink>()
                    for (link in links) {
                        val createdFromServer = extractCreatedFromShortLink(link)
                        val oldCreated = oldMap[link.code]?.created ?: 0L
                        newList.add(
                            CachedShortLink(
                                code = link.code,
                                url = link.url,
                                short = link.short,
                                clicks = link.clicks,
                                created = when {
                                    createdFromServer > 0L -> createdFromServer
                                    oldCreated > 0L -> oldCreated
                                    else -> System.currentTimeMillis()
                                }
                            )
                        )
                    }
                    cachedShortLinks.clear()
                    cachedShortLinks.addAll(newList.sortedByDescending { it.created })
                    saveCachedShortLinks()
                    updateToggleShortLinksLabel()
                    renderShortLinksList()
                }.onFailure { err ->
                    // Nếu server lỗi, vẫn giữ cache hiển thị
                    if (cachedShortLinks.isEmpty()) {
                        val errMsg = err.message ?: "Chưa cài đặt Admin Key"
                        val errBox = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            setPadding(dp(10), dp(15), dp(10), dp(15))
                        }
                        val tvErr = TextView(this@MainActivity).apply {
                            text = "⚠️ $errMsg"
                            setTextColor(Color.parseColor("#F87171"))
                            textSize = 12f
                            gravity = Gravity.CENTER
                        }
                        val btnFixKey = Button(this@MainActivity).apply {
                            text = "🔑 NHẬP ADMIN KEY"
                            background = createGlassBg("#1E293B", "#38BDF8", 0.7f, 16f)
                            setTextColor(Color.parseColor("#38BDF8"))
                            textSize = 11f
                            isAllCaps = false
                            paint.isFakeBoldText = true
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { setMargins(0, dp(10), 0, 0) }
                            setOnClickListener { showAdminKeyDialog() }
                        }
                        errBox.addView(tvErr)
                        errBox.addView(btnFixKey)
                        shortLinksListContainer.addView(errBox)
                    }
                }
            }
        }
    }

    private fun generateAutoShortCode(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val len = (6..8).random()
        return (1..len).joinToString("") { chars.random().toString() }
    }

    private fun showAdminKeyDialog() {
        val currentKey = UrlShortenerManager.getAdminKey(this)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }

        val tvHint = TextView(this).apply {
            text = "Nhập hoặc dán x-api-key (có thể dán chuỗi 32 ký tự từ clipboard):"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setPadding(0, 0, 0, dp(10))
        }

        val editKey = EditText(this).apply {
            setText(currentKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            hint = "Dán Admin Key (x-api-key)..."
            background = createInputBg("#0F172A", "#38BDF8", 16f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val btnPaste = Button(this).apply {
            text = "📋 DÁN TỪ CLIPBOARD"
            background = createGlassBg("#1E293B", "#38BDF8", 0.8f, 16f)
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            isAllCaps = false
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply { setMargins(0, dp(10), 0, 0) }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                if (!clip.isNullOrEmpty()) {
                    editKey.setText(clip.replace(Regex("\\s+"), ""))
                    editKey.setSelection(editKey.text.length)
                    Toast.makeText(this@MainActivity, "Đã dán key!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Clipboard trống!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        container.addView(tvHint)
        container.addView(editKey)
        container.addView(btnPaste)

        AlertDialog.Builder(this)
            .setTitle("🔑 CÀI ĐẶT ADMIN KEY")
            .setView(container)
            .setPositiveButton("LƯU KEY") { _, _ ->
                val newKey = editKey.text.toString().replace(Regex("\\s+"), "")
                if (newKey.isEmpty()) {
                    Toast.makeText(this, "Key không được để trống!", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                UrlShortenerManager.saveAdminKey(this, newKey)
                Toast.makeText(this, "✅ Đã lưu Admin Key an toàn!", Toast.LENGTH_SHORT).show()
                if (shortLinksExpanded) loadShortLinksList()
            }
            .setNegativeButton("HỦY", null)
            .show()
    }

    private fun showDatePicker(onSelected: (Long) -> Unit) {
        val calendar = Calendar.getInstance()
        android.app.DatePickerDialog(
            this,
            { _, year, month, dayOfMonth ->
                val selCal = Calendar.getInstance().apply {
                    set(year, month, dayOfMonth, 23, 59, 59)
                }
                onSelected(selCal.timeInMillis)
            },
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH),
            calendar.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun showShortLinkResultDialog(link: UrlShortenerManager.ShortLink) {
        showShortLinkResultDialog(link.code, link.url, link.short, link.clicks)
    }

    private fun showShortLinkResultDialog(code: String, url: String, shortUrl: String, clicks: Int) {
        val isDirect = code == "direct"
        val isLink = isLinkText(shortUrl)

        val qrBitmap = QrBarcodeUtil.generateQrBitmap(shortUrl, 512)
        // Chỉ tạo mã vạch khi KHÔNG phải link (số điện thoại, chữ/số ngắn)
        val barcodeBitmap = if (!isLink) {
            try { QrBarcodeUtil.generateBarcodeBitmap(shortUrl, 800, 260) } catch (e: Exception) { null }
        } else null

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 30, 40, 30)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val tvShort = TextView(this).apply {
            text = shortUrl
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 15f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 20)
        }
        layout.addView(tvShort)

        val ivQr = ImageView(this).apply {
            setImageBitmap(qrBitmap)
            layoutParams = LinearLayout.LayoutParams(400, 400).apply { setMargins(0, 0, 0, 20) }
            background = createRoundBg("#FFFFFF", 16f)
            setPadding(16, 16, 16, 16)
        }
        layout.addView(ivQr)

        if (barcodeBitmap != null) {
            val ivBarcode = ImageView(this).apply {
                setImageBitmap(barcodeBitmap)
                layoutParams = LinearLayout.LayoutParams(600, 180).apply { setMargins(0, 0, 0, 30) }
                background = createRoundBg("#FFFFFF", 12f)
                setPadding(12, 12, 12, 12)
            }
            layout.addView(ivBarcode)
        }

        val btnRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 15) }
        val btnCopy = Button(this).apply {
            text = "📋 COPY"
            background = createGlassGradient("#0284C7", "#00F2FE", 20f)
            setTextColor(Color.WHITE); textSize = 11f; isAllCaps = false; paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(0, 0, 10, 0) }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Link", shortUrl))
                Toast.makeText(this@MainActivity, "Đã sao chép!", Toast.LENGTH_SHORT).show()
            }
        }
        val btnShare = Button(this).apply {
            text = "📤 CHIA SẺ"
            background = createGlassGradient("#2563EB", "#7C3AED", 20f)
            setTextColor(Color.WHITE); textSize = 11f; isAllCaps = false; paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(10, 0, 0, 0) }
            setOnClickListener {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, shortUrl)
                }
                startActivity(Intent.createChooser(shareIntent, "Chia sẻ"))
            }
        }
        btnRow1.addView(btnCopy)
        btnRow1.addView(btnShare)
        layout.addView(btnRow1)

        val btnRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSaveQr = Button(this).apply {
            text = "💾 LƯU QR PNG"
            background = createGlassBg("#1E293B", "#38BDF8", 0.8f, 20f)
            setTextColor(Color.WHITE); textSize = 11f; isAllCaps = false; paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(if (barcodeBitmap != null) 0 else ViewGroup.LayoutParams.MATCH_PARENT, dp(42), if (barcodeBitmap != null) 1f else 0f).apply {
                if (barcodeBitmap != null) setMargins(0, 0, 10, 0)
            }
            setOnClickListener {
                val uri = QrBarcodeUtil.saveBitmapToGallery(this@MainActivity, qrBitmap, "QR_$code")
                if (uri != null) {
                    Toast.makeText(this@MainActivity, "✅ Đã lưu QR vào Thư viện ảnh!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Lỗi lưu ảnh QR!", Toast.LENGTH_SHORT).show()
                }
            }
        }
        btnRow2.addView(btnSaveQr)

        if (barcodeBitmap != null) {
            val btnSaveBarcode = Button(this).apply {
                text = "💾 LƯU MÃ VẠCH PNG"
                background = createGlassBg("#1E293B", "#38BDF8", 0.8f, 20f)
                setTextColor(Color.WHITE); textSize = 11f; isAllCaps = false; paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(10, 0, 0, 0) }
                setOnClickListener {
                    val uri = QrBarcodeUtil.saveBitmapToGallery(this@MainActivity, barcodeBitmap, "Barcode_$code")
                    if (uri != null) {
                        Toast.makeText(this@MainActivity, "✅ Đã lưu Mã vạch vào Thư viện ảnh!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@MainActivity, "Lỗi lưu ảnh Mã vạch!", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            btnRow2.addView(btnSaveBarcode)
        }
        layout.addView(btnRow2)

        val title = when {
            isDirect && isLink -> "✨ QR LIÊN KẾT"
            isDirect && !isLink -> "✨ QR & MÃ VẠCH"
            else -> "✨ LINK RÚT GỌN / QR"
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(layout)
            .setPositiveButton("ĐÓNG", null)
            .show()
    }

    private fun showEditLinkDialog(link: CachedShortLink) {
        val editUrl = EditText(this).apply {
            setText(link.url)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 20, 40, 20) }
        }
        styleEditText(editUrl, "Nhập URL gốc mới", 1)

        AlertDialog.Builder(this)
            .setTitle("✏️ SỬA LINK RÚT GỌN /${link.code}")
            .setView(editUrl)
            .setPositiveButton("LƯU MỚI") { _, _ ->
                val newUrl = editUrl.text.toString().trim()
                if (newUrl.isEmpty()) {
                    Toast.makeText(this, "URL không được để trống!", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "Đang sửa...", Toast.LENGTH_SHORT).show()
                scope.launch(Dispatchers.IO) {
                    val res = UrlShortenerManager.updateLink(this@MainActivity, link.code, newUrl, null)
                    withContext(Dispatchers.Main) {
                        res.onSuccess {
                            val idx = cachedShortLinks.indexOfFirst { it.code == link.code }
                            if (idx >= 0) {
                                cachedShortLinks[idx] = cachedShortLinks[idx].copy(url = newUrl)
                                saveCachedShortLinks()
                            }
                            Toast.makeText(this@MainActivity, "✅ Đã cập nhật thành công!", Toast.LENGTH_SHORT).show()
                            renderShortLinksList()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, err.message ?: "Lỗi sửa link!", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("HỦY", null)
            .show()
    }

    private fun showDeleteLinkConfirmDialog(link: CachedShortLink) {
        AlertDialog.Builder(this)
            .setTitle("🗑️ XÁC NHẬN XÓA LINK")
            .setMessage("Bạn có chắc chắn muốn xóa link rút gọn /${link.code} không?\nHành động này không thể hoàn tác.")
            .setPositiveButton("XÓA LINK") { _, _ ->
                Toast.makeText(this, "Đang xóa...", Toast.LENGTH_SHORT).show()
                scope.launch(Dispatchers.IO) {
                    val res = UrlShortenerManager.deleteLink(this@MainActivity, link.code)
                    withContext(Dispatchers.Main) {
                        res.onSuccess {
                            cachedShortLinks.removeAll { it.code == link.code }
                            saveCachedShortLinks()
                            updateToggleShortLinksLabel()
                            renderShortLinksList()
                            Toast.makeText(this@MainActivity, "✅ Đã xóa link rút gọn!", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, err.message ?: "Lỗi xóa link!", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("HỦY", null)
            .show()
    }

    private fun showAppFilterDialog() {
        val filterMap = linkedMapOf<String, String>("ALL" to "Tất cả (ALL)")
        val pm = packageManager
        for (pkg in selectedApps) {
            val label = try {
                val info = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(info).toString()
            } catch (e: Exception) {
                when (pkg) {
                    "com.facebook.orca" -> "Messenger"
                    "org.telegram.messenger" -> "Telegram"
                    "com.discord" -> "Discord"
                    "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> "TikTok"
                    else -> pkg
                }
            }
            filterMap[pkg] = label
        }

        val keys = filterMap.keys.toTypedArray()
        val labels = filterMap.values.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("📱 Chọn Ứng Dụng Lọc Nhật Ký")
            .setItems(labels) { _, which ->
                currentLogFilterPkg = keys[which]
                if (::btnAppFilterSelector.isInitialized) {
                    btnAppFilterSelector.text = "📱 Lọc ứng dụng: ${labels[which]}  ▼"
                }
                renderLogs(this@MainActivity)
            }
            .show()
    }

    private fun renderLogs(context: Context) {
        if (!::logListContainer.isInitialized) return
        logListContainer.removeAllViews()

        val logs = AppLog.getLogs(context, currentLogFilterPkg)
        if (logs.isEmpty()) {
            logListContainer.addView(TextView(context).apply {
                text = "📋 CHƯA CÓ NHẬT KÝ NÀO TRONG 7 NGÀY QUA"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(40, 60, 40, 60)
            })
            return
        }

        var currentDate = ""
        for (item in logs) {
            if (item.date != currentDate) {
                currentDate = item.date
                logListContainer.addView(TextView(context).apply {
                    text = "--- 📅 Ngày $currentDate ---"
                    setTextColor(Color.parseColor("#38BDF8"))
                    textSize = 13f
                    paint.isFakeBoldText = true
                    gravity = Gravity.CENTER
                    setPadding(0, 30, 0, 15)
                })
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = createGlassBg("#0F172A", "#38BDF8", 0.65f, 24f)
                setPadding(32, 28, 32, 28)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, 20) }
            }

            val row1 = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvApp = TextView(context).apply {
                text = "📱 ${item.appName}"
                setTextColor(Color.parseColor("#818CF8"))
                textSize = 13f
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvTime = TextView(context).apply {
                text = "⏱️ ${item.time}"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
            }
            row1.addView(tvApp)
            row1.addView(tvTime)
            card.addView(row1)

            val badgeBg = if (item.isReplied) "#163824" else "#381616"
            val badgeTextColor = if (item.isReplied) "#4ADE80" else "#F87171"

            val statusBadge = TextView(context).apply {
                text = if (item.isReplied) "🟢 ${item.status}" else "🔴 ${item.status}"
                setTextColor(Color.parseColor(badgeTextColor))
                textSize = 11f
                paint.isFakeBoldText = true
                background = createRoundBg(badgeBg, 12f)
                setPadding(20, 8, 20, 8)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 12, 0, 16) }
            }
            card.addView(statusBadge)

            val tvMsg = TextView(context).apply {
                text = "📩 ${item.sender}: ${item.message}"
                setTextColor(Color.WHITE)
                textSize = 13f
                setLineSpacing(4f, 1f)
            }
            card.addView(tvMsg)

            if (item.reply.isNotEmpty()) {
                val tvReply = TextView(context).apply {
                    text = "🤖 Reply: ${item.reply}"
                    setTextColor(Color.parseColor("#FBBF24"))
                    textSize = 12f
                    setPadding(0, 10, 0, 0)
                    setLineSpacing(4f, 1f)
                }
                card.addView(tvReply)
            }

            logListContainer.addView(card)
        }
    }

    override fun onResume() {
        super.onResume()
        checkPermissions()
    }

    private fun checkPermissions() {
        if (!::btnRow.isInitialized) return
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val isBatteryOptIgnored = pm.isIgnoringBatteryOptimizations(packageName)
        val notifListeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        val isNotifGranted = notifListeners.contains(packageName)

        btnNotif.visibility = if (isNotifGranted) View.GONE else View.VISIBLE
        btnBattery.visibility = if (isBatteryOptIgnored) View.GONE else View.VISIBLE

        if (isNotifGranted && isBatteryOptIgnored) {
            btnRow.visibility = View.GONE
        } else {
            btnRow.visibility = View.VISIBLE
        }
    }

    private fun checkForUpdate(silent: Boolean) {
        if (!silent) Toast.makeText(this, "Đang kiểm tra cập nhật...", Toast.LENGTH_SHORT).show()
        val versionUrl = UpdateChecker.getVersionUrl(this)

        scope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
                val req = Request.Builder().url(versionUrl).build()
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        if (!silent) withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Không có bản cập nhật nào!", Toast.LENGTH_SHORT).show() }
                        return@use
                    }
                    val bodyStr = res.body?.string() ?: ""
                    val json = JSONObject(bodyStr)

                    val remoteTag = json.optString("version", "")
                    val notes = json.optString("changelog", "Không có thông tin mới.")
                    val link = json.optString("url", "")

                    val updatePrefs = getSharedPreferences("autoreply_update", Context.MODE_PRIVATE)
                    val savedTag = updatePrefs.getString("last_tag", "") ?: ""

                    withContext(Dispatchers.Main) {
                        if (remoteTag.isNotEmpty() && link.isNotEmpty() && remoteTag != savedTag) {
                            val doUpdate = {
                                updatePrefs.edit().putString("last_tag", remoteTag).apply()
                                tvVersionHeader.text = remoteTag
                                btnUpdateHeader.visibility = View.GONE
                                downloadAndInstallApk(link)
                            }

                            btnUpdateHeader.visibility = View.VISIBLE
                            btnUpdateHeader.setOnClickListener { doUpdate() }

                            if (!silent) {
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("🚀 Có bản mới: $remoteTag")
                                    .setMessage(notes)
                                    .setPositiveButton("CÀI ĐẶT NGAY") { _, _ -> doUpdate() }
                                    .setNegativeButton("ĐỂ SAU", null)
                                    .show()
                            }
                        } else {
                            btnUpdateHeader.visibility = View.GONE
                            if (!silent) Toast.makeText(this@MainActivity, "Đã là bản mới nhất ($savedTag)!", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (e: Exception) {
                if (!silent) withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Lỗi kết nối máy chủ cập nhật!", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun loadRanges() {
        val defaultRanges = "[{\"sh\":0,\"sm\":0,\"eh\":6,\"em\":35},{\"sh\":7,\"sm\":0,\"eh\":11,\"em\":0},{\"sh\":13,\"sm\":0,\"eh\":17,\"em\":30}]"
        val jsonStr = prefs.getString("busy_ranges", defaultRanges) ?: defaultRanges
        timeRanges.clear()
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) timeRanges.add(arr.getJSONObject(i))
        } catch (e: Exception) { e.printStackTrace() }
    }

    private fun saveRanges() {
        val arr = JSONArray()
        timeRanges.forEach { arr.put(it) }
        prefs.edit().putString("busy_ranges", arr.toString()).apply()
    }

    @SuppressLint("DefaultLocale")
    private fun renderTimeRanges() {
        rangesContainer.removeAllViews()
        for (i in timeRanges.indices) {
            val obj = timeRanges[i]
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 15, 0, 15) }
            val tvTime = TextView(this).apply {
                text = "⏱️ ${String.format("%02d:%02d", obj.getInt("sh"), obj.getInt("sm"))}  ➜  ${String.format("%02d:%02d", obj.getInt("eh"), obj.getInt("em"))}"
                setTextColor(Color.parseColor("#FFCA28")); textSize = 15f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    TimePickerDialog(this@MainActivity, { _, h, m ->
                        obj.put("sh", h); obj.put("sm", m)
                        TimePickerDialog(this@MainActivity, { _, eh2, em2 ->
                            obj.put("eh", eh2); obj.put("em", em2); renderTimeRanges()
                        }, obj.getInt("eh"), obj.getInt("em"), true).show()
                    }, obj.getInt("sh"), obj.getInt("sm"), true).show()
                }
            }
            val btnDel = Button(this).apply {
                text = "XÓA"
                setTextColor(Color.WHITE)
                textSize = 12f
                isAllCaps = false
                paint.isFakeBoldText = true
                background = createGlassGradient("#DC2626", "#991B1B", 16f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
                setOnClickListener { timeRanges.removeAt(i); renderTimeRanges() }
            }
            row.addView(tvTime); row.addView(btnDel); rangesContainer.addView(row)
        }
    }

    private fun isRelevantApp(pkg: String, label: String): Boolean {
        val lowerPkg = pkg.lowercase()
        if (lowerPkg.contains("cloudflare") || lowerPkg.contains("onedot") ||
            lowerPkg.contains("calculator") || lowerPkg.contains("setting") ||
            lowerPkg.contains("keyboard") || lowerPkg.contains("launcher") ||
            lowerPkg.contains("camera") || lowerPkg.contains("gallery") ||
            lowerPkg.contains("clock") || lowerPkg.contains("weather")) {
            return false
        }
        return true
    }

    private fun renderApps() {
        appsContainer.removeAllViews()
        val pm = packageManager

        scope.launch(Dispatchers.IO) {
            val appList = selectedApps.toList()
            val labels = mutableListOf<String>()
            for (pkg in appList) {
                try {
                    val info = pm.getApplicationInfo(pkg, 0)
                    labels.add(pm.getApplicationLabel(info).toString())
                } catch (e: Exception) {
                    labels.add(pkg)
                }
            }

            withContext(Dispatchers.Main) {
                val tvSummary = TextView(this@MainActivity).apply {
                    text = if (labels.isEmpty()) "Chưa chọn ứng dụng nào" else "Đang chọn (${labels.size}): " + labels.joinToString(", ")
                    setTextColor(Color.parseColor("#38BDF8"))
                    textSize = 14f
                    setLineSpacing(4f, 1f)
                }
                appsContainer.addView(tvSummary)
            }
        }
    }

    private fun showAddAppDialog() {
        Toast.makeText(this, "Đang tải danh sách ứng dụng...", Toast.LENGTH_SHORT).show()

        scope.launch(Dispatchers.IO) {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
            val apps = pm.queryIntentActivities(intent, 0)

            val appData = apps.map {
                Triple(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.loadIcon(pm))
            }.filter { isRelevantApp(it.second, it.first) }.sortedBy { it.first.lowercase() }

            val tempSelectedApps = mutableSetOf<String>().apply { addAll(selectedApps) }

            withContext(Dispatchers.Main) {
                val scrollView = ScrollView(this@MainActivity)
                val listLayout = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(40, 20, 40, 20)
                }

                for (app in appData) {
                    val appName = app.first
                    val pkg = app.second
                    val icon = app.third

                    val row = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, 20, 0, 20)
                        isClickable = true
                    }

                    val cb = CheckBox(this@MainActivity).apply {
                        isChecked = tempSelectedApps.contains(pkg)
                        isClickable = false
                    }

                    val iv = ImageView(this@MainActivity).apply {
                        setImageDrawable(icon)
                        layoutParams = LinearLayout.LayoutParams(80, 80).apply { setMargins(20, 0, 30, 0) }
                    }

                    val tv = TextView(this@MainActivity).apply {
                        text = appName
                        setTextColor(Color.WHITE)
                        textSize = 16f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }

                    row.addView(cb)
                    row.addView(iv)
                    row.addView(tv)

                    row.setOnClickListener {
                        cb.isChecked = !cb.isChecked
                        if (cb.isChecked) tempSelectedApps.add(pkg) else tempSelectedApps.remove(pkg)
                    }

                    listLayout.addView(row)
                }

                scrollView.addView(listLayout)

                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Chọn Ứng Dụng Hỗ Trợ")
                    .setView(scrollView)
                    .setPositiveButton("XONG") { _, _ ->
                        selectedApps.clear()
                        selectedApps.addAll(tempSelectedApps)
                        prefs.edit().putStringSet("allowed_apps", selectedApps).apply()
                        renderApps()
                    }
                    .setNegativeButton("HỦY", null)
                    .show()
            }
        }
    }

    private fun downloadAndInstallApk(url: String) {
        Toast.makeText(this, "Đang tải bản cập nhật, vui lòng đợi...", Toast.LENGTH_LONG).show()
        scope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient()
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw Exception("Lỗi khi tải file cập nhật (${response.code})")
                    val apkFile = File(cacheDir, "autoreply_update.apk")
                    response.body?.byteStream()?.use { input ->
                        apkFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        installApk(apkFile)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Lỗi khi tải: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun installApk(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!packageManager.canRequestPackageInstalls()) {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
                Toast.makeText(this, "Vui lòng BẬT QUYỀN Cài đặt ứng dụng và bấm CẬP NHẬT lại!", Toast.LENGTH_LONG).show()
                return
            }
        }

        val apkUri = FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            apkFile
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        scope.cancel()
    }
}