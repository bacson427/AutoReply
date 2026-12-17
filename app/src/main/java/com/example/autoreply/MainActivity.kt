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
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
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
        val dateStr = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault()).format(java.util.Date(now))
        val timeStr = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(now))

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
        
        val cutoff = now - 7 * 24 * 60 * 60 * 1000L // 7 ngày trước (Tự động xóa tin nhắn quá 7 ngày)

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

        return result.reversed() // Tin mới nhất hiển thị trên đầu
    }

    fun load(context: Context): String {
        return getLogs(context).joinToString("\n\n") { 
            "${it.date} ${it.time} [${it.appName}] ${it.sender}: ${it.message} (${it.status})"
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences("AutoReplyLogsJson", Context.MODE_PRIVATE).edit().remove("logs_json").apply()
        _logsFlow.tryEmit(Unit)
    }
}

@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode")
class MainActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var prefs: SharedPreferences
    
    // UI Elements
    private lateinit var switchMaster: Switch
    private lateinit var switchAI: Switch
    private lateinit var switchManualBusy: Switch
    private lateinit var cardMaster: LinearLayout
    private lateinit var cardAI: LinearLayout
    private lateinit var cardManual: LinearLayout

    // Config Inputs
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
    
    // Log UI Elements
    private lateinit var btnAppFilterSelector: Button
    private lateinit var logListContainer: LinearLayout
    private var currentLogFilterPkg = "ALL"
    
    private var timeRanges = mutableListOf<JSONObject>()
    private var selectedApps = mutableSetOf<String>()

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
        
        prefs = getSharedPreferences("AutoReplyPrefs", Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        
        // Auto-save hidden server configurations
        prefs.edit()
            .putString("server_url", "https://autoreply-server.vercel.app")
            .putString("bot_secret", "nguyenbacson04022007")
            .apply()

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

        // --- HEADER ---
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
            text = "AUTO REPLY NGUYỄN BẮC SƠN"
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
            setOnClickListener {
                checkForUpdate(silent = false)
            }
        }

        titleContainer.addView(titleView)
        titleContainer.addView(tvVersionHeader)

        btnUpdateHeader = Button(this).apply {
            text = "CẬP NHẬT"
            background = createGlassGradient("#FF9800", "#F59E0B", 50f)
            setTextColor(Color.WHITE)
            textSize = 12f
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90)
            setPadding(30, 0, 30, 0)
            visibility = View.GONE
        }

        headerLayout.addView(logoView)
        headerLayout.addView(titleContainer)
        headerLayout.addView(btnUpdateHeader)
        
        // --- TAB BAR (iOS Liquid Glass Capsule - Di chuyển kéo thả được) ---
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

        // --- CONTENT FRAME ---
        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // ==================== TAB 1: ĐIỀU KHIỂN ====================
        val scrollTab1 = ScrollView(this)
        val tab1Layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 60)
            layoutTransition = LayoutTransition()
        }
        
        // Quyền & Pin
        btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 40) }
        btnNotif = Button(this).apply {
            text = "Quyền Thông Báo"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0,0,10,0) }
            background = createGlassBg("#1E293B", "#38BDF8", 0.7f, 24f)
            setTextColor(Color.WHITE)
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        btnBattery = Button(this).apply {
            text = "Tắt Tối Ưu Pin"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(10,0,0,0) }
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

        // Các công tắc chính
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
        switchManualBusy = Switch(this).apply {
            text = "CHATBOT (Báo bận thủ công)"
            setTextColor(Color.parseColor("#FF9800")); textSize = 15f; paint.isFakeBoldText = true; setPadding(30, 40, 30, 40)
            isChecked = prefs.getBoolean("manual_busy_on", false)
        }
        cardManual.addView(switchManualBusy)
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

        // Bảng tra cứu Lệnh Từ Xa (Thu gọn / Mở rộng)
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
        val scrollTab2 = ScrollView(this).apply { visibility = View.GONE }
        val tab2Layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 60)
            layoutTransition = LayoutTransition()
            isFocusableInTouchMode = true
        }

        // 1. MY
        val cardMyNames = createCard()
        cardMyNames.addView(TextView(this).apply {
            text = "👤 MY:"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        editMyNames = EditText(this).apply {
            setText(prefs.getString("my_names", "Nguyễn Bắc Sơn, Sơn, Son, bacson427"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editMyNames, "Nguyễn Bắc Sơn, Sơn, Son, ...", 1)
        cardMyNames.addView(editMyNames)
        tab2Layout.addView(cardMyNames)

        // 2. Ứng Dụng Hỗ Trợ
        val cardApp = createCard()
        val appHeaderLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(40, 30, 40, 10); gravity = Gravity.CENTER_VERTICAL }
        appHeaderLayout.addView(TextView(this).apply { text = "📱 ỨNG DỤNG HỖ TRỢ:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        appHeaderLayout.addView(Button(this).apply { text = "+ THÊM"; background = createGlassGradient("#0284C7", "#00F2FE", 20f); setTextColor(Color.WHITE); textSize = 12f; setPadding(20,0,20,0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90); setOnClickListener { showAddAppDialog() } })
        cardApp.addView(appHeaderLayout)
        appsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 30); layoutTransition = LayoutTransition() }
        cardApp.addView(appsContainer)
        tab2Layout.addView(cardApp)
        renderApps()

        // 3. YES_NAME
        val cardYesName = createCard()
        cardYesName.addView(TextView(this).apply {
            text = "👤 YES_NAME:"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        editYesName = EditText(this).apply {
            setText(prefs.getString("yes_name", ""))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editYesName, "Sơn, Bắc Sơn", 2)
        cardYesName.addView(editYesName)
        tab2Layout.addView(cardYesName)

        // 4. NO_NAME
        val cardNoName = createCard()
        cardNoName.addView(TextView(this).apply {
            text = "🚫 NO_NAME:"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        editNoName = EditText(this).apply {
            setText(prefs.getString("no_name", ""))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editNoName, "Sếp, Vay Tiền", 2)
        cardNoName.addView(editNoName)
        tab2Layout.addView(cardNoName)

        // 5. Khung Giờ Bận Tự Động
        val cardTime = createCard()
        val timeHeaderLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(40, 30, 40, 10); gravity = Gravity.CENTER_VERTICAL }
        timeHeaderLayout.addView(TextView(this).apply { text = "⏰ HẸN GIỜ BẬN TỰ ĐỘNG:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        timeHeaderLayout.addView(Button(this).apply { text = "+ THÊM"; background = createGlassGradient("#059669", "#34D399", 20f); setTextColor(Color.WHITE); textSize = 12f; setPadding(20,0,20,0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90); setOnClickListener { timeRanges.add(JSONObject().put("sh", 0).put("sm", 0).put("eh", 0).put("em", 0)); renderTimeRanges() } })
        cardTime.addView(timeHeaderLayout)
        rangesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 30); layoutTransition = LayoutTransition(); alpha = if (switchManualBusy.isChecked) 0.3f else 1.0f }
        cardTime.addView(rangesContainer)
        tab2Layout.addView(cardTime)
        renderTimeRanges()

        // 6. Nội dung báo bận
        val defaultBusyMsg = "Xin lỗi, tôi đang bận có gì liên hệ lại sau!\nBạn có thể liên hệ với tôi theo:\n- Nguyễn Bắc Sơn\n- Phone: +84 34 743 2736\n- Gmail: bacson20062007@gmail.com\n- Website: nguyenbacson.io.vn\n\n(Đây là Bot tự động trả lời)"
        val cardMsg = createCard()
        cardMsg.addView(TextView(this).apply { text = "📝 CHATBOT:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10) })
        editBusyMsg = EditText(this).apply {
            setText(prefs.getString("busy_msg", defaultBusyMsg))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editBusyMsg, "", 3)
        cardMsg.addView(editBusyMsg)
        tab2Layout.addView(cardMsg)

        // 7. Tính cách AI
        val cardPrompt = createCard()
        cardPrompt.addView(TextView(this).apply {
            text = "🧠 AI PROMPT:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        val defaultPrompt = "Bạn là Sơn, sinh viên 19 tuổi, đang nhắn tin với bạn bè thân thiết. Trả lời bằng tiếng Việt, cực kỳ ngắn gọn (1 câu), tự nhiên, thân mật. Xưng \"t\" hoặc \"tui\", gọi bạn là \"m\" hoặc \"ông/bà\". KHÔNG dùng các câu xã giao kiểu trợ lý ảo. Không xưng là AI. Không dùng markdown."
        editPrompt = EditText(this).apply {
            setText(prefs.getString("ai_prompt", defaultPrompt))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
        }
        styleEditText(editPrompt, "", 4)
        cardPrompt.addView(editPrompt)
        tab2Layout.addView(cardPrompt)

        // 8. Số lần trả lời tối đa
        val cardMaxReply = createCard()
        cardMaxReply.addView(TextView(this).apply {
            text = "🔢 SỐ LẦN TRẢ LỜI TỐI ĐA (MỖI NGƯỜI):"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 30, 40, 10)
        })
        editMaxReplyCount = EditText(this).apply {
            setText(prefs.getString("max_reply_count", "1"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(40, 0, 40, 30) }
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        styleEditText(editMaxReplyCount, "1 (Rep 1 lần cho 1 người, 0 = Không giới hạn)", 1)
        cardMaxReply.addView(editMaxReplyCount)
        tab2Layout.addView(cardMaxReply)

        // Nút Lưu Toàn Bộ Cấu Hình (Liquid Glass Gradient Button)
        tab2Layout.addView(Button(this).apply {
            text = "✨ LƯU TOÀN BỘ CẤU HÌNH"
            background = createGlassGradient("#2563EB", "#7C3AED", 100f)
            setTextColor(Color.WHITE)
            textSize = 16f
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 140).apply { setMargins(0, 20, 0, 40) }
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
        val scrollTab3 = ScrollView(this).apply { visibility = View.GONE }
        val tab3Layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 60) }
        
        // App Filter Selector Button in Tab 3 (Liquid Glass Dropdown)
        btnAppFilterSelector = Button(this).apply {
            text = "📱 Lọc ứng dụng: Tất cả (ALL)  ▼"
            textSize = 13f
            paint.isFakeBoldText = true
            background = createGlassGradient("#0284C7", "#00F2FE", 24f)
            setTextColor(Color.WHITE)
            setPadding(40, 0, 40, 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 110).apply { setMargins(0, 0, 0, 20) }
            setOnClickListener {
                showAppFilterDialog()
            }
        }
        tab3Layout.addView(btnAppFilterSelector)

        // Action Bar for Logs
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
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, 100, 1f).apply { setMargins(0, 0, 10, 0) }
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
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, 100, 1f).apply { setMargins(10, 0, 0, 0) }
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

        // Render logs initially
        renderLogs(this)

        // Xử lý chuyển Tab (Liquid Glass Tab Switching)
        fun updateTabStyles(selectedBtn: Button) {
            btnTab1.background = createGlassBg("#1E293B", "#334155", 0.4f, 50f); btnTab1.setTextColor(Color.parseColor("#94A3B8"))
            btnTab2.background = createGlassBg("#1E293B", "#334155", 0.4f, 50f); btnTab2.setTextColor(Color.parseColor("#94A3B8"))
            btnTab3.background = createGlassBg("#1E293B", "#334155", 0.4f, 50f); btnTab3.setTextColor(Color.parseColor("#94A3B8"))
            
            selectedBtn.background = createGlassGradient("#2563EB", "#00F2FE", 50f)
            selectedBtn.setTextColor(Color.WHITE)
        }
        updateTabStyles(btnTab1)

        btnTab1.setOnClickListener { updateTabStyles(btnTab1); scrollTab1.visibility = View.VISIBLE; scrollTab2.visibility = View.GONE; scrollTab3.visibility = View.GONE }
        btnTab2.setOnClickListener { updateTabStyles(btnTab2); scrollTab1.visibility = View.GONE; scrollTab2.visibility = View.VISIBLE; scrollTab3.visibility = View.GONE }
        btnTab3.setOnClickListener { updateTabStyles(btnTab3); scrollTab1.visibility = View.GONE; scrollTab2.visibility = View.GONE; scrollTab3.visibility = View.VISIBLE; renderLogs(this@MainActivity); scrollTab3.post { scrollTab3.fullScroll(ScrollView.FOCUS_UP) } }

        // Gắn vào giao diện
        contentFrame.addView(scrollTab1)
        contentFrame.addView(scrollTab2)
        contentFrame.addView(scrollTab3)

        rootLayout.addView(headerLayout)
        rootLayout.addView(tabBar)
        rootLayout.addView(contentFrame)
        setContentView(rootLayout)

        scope.launch {
            AppLog.logsFlow.collect {
                renderLogs(this@MainActivity)
            }
        }

        // Tự động kiểm tra bản cập nhật ngầm khi mở app
        checkForUpdate(silent = true)
        checkPermissions()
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
                    text = "🤖 Trả lời: ${item.reply}"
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
                paint.isFakeBoldText = true
                background = createGlassGradient("#DC2626", "#991B1B", 16f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90)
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