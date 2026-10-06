package com.example.autoreply

import android.animation.LayoutTransition
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

object AppLog {
    private val _logs = MutableSharedFlow<String>(replay = 100)
    val logs = _logs.asSharedFlow()
    fun add(message: String) { _logs.tryEmit(message) }
}

@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode")
class MainActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var prefs: SharedPreferences
    
    // UI Elements
    private lateinit var switchMaster: Switch
    private lateinit var switchAI: Switch
    private lateinit var switchManualBusy: Switch
    private lateinit var editBusyMsg: EditText
    private lateinit var rangesContainer: LinearLayout
    private lateinit var appsContainer: LinearLayout
    
    // Data
    private var timeRanges = mutableListOf<JSONObject>()
    private var selectedApps = mutableSetOf<String>()

    // Lắng nghe thay đổi từ Remote Command để update Giao diện ngay lập tức
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, key ->
        when (key) {
            "master_on" -> {
                val isOn = sharedPrefs.getBoolean("master_on", true)
                if (switchMaster.isChecked != isOn) switchMaster.isChecked = isOn
            }
            "ai_on" -> {
                val isOn = sharedPrefs.getBoolean("ai_on", true)
                if (switchAI.isChecked != isOn) switchAI.isChecked = isOn
            }
            "manual_busy_on" -> {
                val isOn = sharedPrefs.getBoolean("manual_busy_on", false)
                if (switchManualBusy.isChecked != isOn) switchManualBusy.isChecked = isOn
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("AutoReplyPrefs", Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        
        loadRanges()
        selectedApps = prefs.getStringSet("allowed_apps", setOf("com.facebook.orca", "org.telegram.messenger", "com.discord", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"))?.toMutableSet() ?: mutableSetOf()

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F0F13")) // Nền đen sâu hiện đại
        }

        // --- HEADER (GHIM CHẾT) ---
        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 40, 40, 40)
            setBackgroundColor(Color.parseColor("#1C1C24")) // Màu nền header
            elevation = 12f // Đổ bóng
        }
        
        val logoView = ImageView(this).apply {
            setImageResource(R.mipmap.logo)
            layoutParams = LinearLayout.LayoutParams(120, 120).apply { setMargins(0, 0, 30, 0) }
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://nguyenbacson.io.vn"))) }
        }
        
        val titleView = TextView(this).apply {
            text = "AUTO REPLY\nNGUYỄN BẮC SƠN"
            textSize = 16f
            setTextColor(Color.parseColor("#4CAF50"))
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        headerLayout.addView(logoView)
        headerLayout.addView(titleView)
        
        // --- TAB BAR LƯỚT NGANG ---
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(20, 20, 20, 20)
            setBackgroundColor(Color.parseColor("#121215"))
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

        // TAB 1: ĐIỀU KHIỂN
        val scrollTab1 = ScrollView(this)
        val tab1Layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 60)
            layoutTransition = LayoutTransition()
        }
        
        // Quyền & Pin
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, 40) }
        btnRow.addView(Button(this).apply {
            text = "Quyền Thông Báo"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0,0,10,0) }
            background = createRoundBg("#2B2B36")
            setTextColor(Color.WHITE)
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        })
        btnRow.addView(Button(this).apply {
            text = "Tắt Tối Ưu Pin"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(10,0,0,0) }
            background = createRoundBg("#D32F2F")
            setTextColor(Color.WHITE)
            setOnClickListener {
                try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:$packageName") }) }
                catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        })
        tab1Layout.addView(btnRow)

        // Các công tắc
        val cardMaster = createCard()
        switchMaster = Switch(this).apply {
            text = "ALL"
            setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(30, 40, 30, 40)
            isChecked = prefs.getBoolean("master_on", true)
        }
        cardMaster.addView(switchMaster)
        tab1Layout.addView(cardMaster)

        val cardAI = createCard()
        switchAI = Switch(this).apply {
            text = "AI"
            setTextColor(Color.parseColor("#BBBBBB")); textSize = 15f; setPadding(30, 40, 30, 40)
            isChecked = prefs.getBoolean("ai_on", true)
        }
        cardAI.addView(switchAI)
        tab1Layout.addView(cardAI)

        val cardManual = createCard()
        switchManualBusy = Switch(this).apply {
            text = "CHATBOT"
            setTextColor(Color.parseColor("#FF9800")); textSize = 15f; paint.isFakeBoldText = true; setPadding(30, 40, 30, 40)
            isChecked = prefs.getBoolean("manual_busy_on", false)
        }
        cardManual.addView(switchManualBusy)
        tab1Layout.addView(cardManual)
        
        // --- LOGIC ĐỒNG BỘ CÁC CÔNG TẮC ---
        switchMaster.setOnCheckedChangeListener { _, isChecked -> 
            prefs.edit().putBoolean("master_on", isChecked).apply()
            if (!isChecked) {
                switchAI.isChecked = false
                switchManualBusy.isChecked = false
            } else if (!switchAI.isChecked && !switchManualBusy.isChecked) {
                switchAI.isChecked = true // Mặc định bật AI khi gạt ALL lên
            }
        }
        
        switchAI.setOnCheckedChangeListener { _, isChecked -> 
            prefs.edit().putBoolean("ai_on", isChecked).apply()
            if (!isChecked && !switchManualBusy.isChecked) {
                switchMaster.isChecked = false
            } else if (isChecked && !switchMaster.isChecked) {
                switchMaster.isChecked = true
            }
        }
        
        switchManualBusy.setOnCheckedChangeListener { _, isChecked -> 
            prefs.edit().putBoolean("manual_busy_on", isChecked).apply() 
            rangesContainer.alpha = if (isChecked) 0.3f else 1.0f
            if (!isChecked && !switchAI.isChecked) {
                switchMaster.isChecked = false
            } else if (isChecked && !switchMaster.isChecked) {
                switchMaster.isChecked = true
            }
        }

        scrollTab1.addView(tab1Layout)


        // TAB 2: CẤU HÌNH
        val scrollTab2 = ScrollView(this).apply { visibility = android.view.View.GONE }
        val tab2Layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 60)
            layoutTransition = LayoutTransition()
        }

        // App Hỗ Trợ
        val cardApp = createCard()
        val appHeaderLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(40, 40, 40, 20); gravity = Gravity.CENTER_VERTICAL }
        appHeaderLayout.addView(TextView(this).apply { text = "📱 APP:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        appHeaderLayout.addView(Button(this).apply { text = "+ THÊM"; background = createRoundBg("#03A9F4"); setTextColor(Color.WHITE); textSize = 12f; setPadding(20,0,20,0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90); setOnClickListener { showAddAppDialog() } })
        cardApp.addView(appHeaderLayout)
        appsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 30); layoutTransition = LayoutTransition() }
        cardApp.addView(appsContainer)
        tab2Layout.addView(cardApp)
        renderApps()

        // Khung Giờ Bận
        val cardTime = createCard()
        val timeHeaderLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(40, 40, 40, 20); gravity = Gravity.CENTER_VERTICAL }
        timeHeaderLayout.addView(TextView(this).apply { text = "⏰ Hẹn giờ tự động:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        timeHeaderLayout.addView(Button(this).apply { text = "+ THÊM"; background = createRoundBg("#4CAF50"); setTextColor(Color.WHITE); textSize = 12f; setPadding(20,0,20,0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90); setOnClickListener { timeRanges.add(JSONObject().put("sh", 0).put("sm", 0).put("eh", 0).put("em", 0)); renderTimeRanges() } })
        cardTime.addView(timeHeaderLayout)
        rangesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 0, 40, 30); layoutTransition = LayoutTransition() }
        cardTime.addView(rangesContainer)
        tab2Layout.addView(cardTime)
        renderTimeRanges()

        // Nội dung bận
        val defaultBusyMsg = "Xin lỗi, tôi đang bận có gì liên hệ lại sau!\nBạn có thể liên hệ với tôi theo:\n- Nguyễn Bắc Sơn\n- Phone: +84 34 743 2736\n- Gmail: bacson20062007@gmail.com\n- Website: nguyenbacson.io.vn\n\n(Đây là Bot tự động trả lời)"
        val cardMsg = createCard()
        cardMsg.addView(TextView(this).apply { text = "📝 Nội dung báo bận:"; setTextColor(Color.WHITE); textSize = 16f; paint.isFakeBoldText = true; setPadding(40, 40, 40, 10) })
        editBusyMsg = EditText(this).apply { setTextColor(Color.WHITE); setHintTextColor(Color.DKGRAY); setText(prefs.getString("busy_msg", defaultBusyMsg)); setPadding(40, 20, 40, 40); minLines = 3; background = null }
        cardMsg.addView(editBusyMsg)
        tab2Layout.addView(cardMsg)

        // Nút Lưu
        tab2Layout.addView(Button(this).apply {
            text = "LƯU CẤU HÌNH"
            background = createRoundBg("#2196F3", 100f)
            setTextColor(Color.WHITE)
            textSize = 16f
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 140).apply { setMargins(0, 20, 0, 40) }
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("Xác nhận").setMessage("Lưu toàn bộ thay đổi?").setPositiveButton("LƯU") { _, _ ->
                    prefs.edit().putString("busy_msg", editBusyMsg.text.toString()).apply()
                    saveRanges()
                    editBusyMsg.clearFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                    imm.hideSoftInputFromWindow(editBusyMsg.windowToken, 0)
                    Toast.makeText(this@MainActivity, "Đã lưu!", Toast.LENGTH_SHORT).show()
                }.setNegativeButton("HỦY", null).show()
            }
        })

        // Cập nhật OTA
        val cardUpdate = createCard()
        val updateLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(40, 40, 40, 40) }
        var currentVersionName = "1.0"
        try { currentVersionName = packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0" } catch (e: Exception) {}
        updateLayout.addView(TextView(this).apply { text = "Phiên bản hiện tại: v$currentVersionName"; setTextColor(Color.parseColor("#AAAAAA")); textSize = 15f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        updateLayout.addView(Button(this).apply { text = "CẬP NHẬT"; background = createRoundBg("#FF9800"); setTextColor(Color.WHITE); textSize = 13f; paint.isFakeBoldText = true; setPadding(30,0,30,0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 100); setOnClickListener { checkForUpdate() } })
        cardUpdate.addView(updateLayout)
        tab2Layout.addView(cardUpdate)
        
        scrollTab2.addView(tab2Layout)


        // TAB 3: NHẬT KÝ
        val scrollTab3 = ScrollView(this).apply { visibility = android.view.View.GONE }
        val tab3Layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 60) }
        val logContainer = createCard()
        val logTextView = TextView(this).apply { text = "--- 📊 LOG SYSTEM ---\n\n"; textSize = 12f; setTextColor(Color.parseColor("#81C784")); setPadding(40, 40, 40, 40) }
        logContainer.addView(logTextView)
        tab3Layout.addView(logContainer)
        scrollTab3.addView(tab3Layout)

        // Xử lý chuyển Tab
        fun updateTabStyles(selectedBtn: Button) {
            btnTab1.background = null; btnTab1.setTextColor(Color.parseColor("#888888"))
            btnTab2.background = null; btnTab2.setTextColor(Color.parseColor("#888888"))
            btnTab3.background = null; btnTab3.setTextColor(Color.parseColor("#888888"))
            
            selectedBtn.background = createRoundBg("#2B2B36", 50f)
            selectedBtn.setTextColor(Color.WHITE)
        }
        updateTabStyles(btnTab1) // Mặc định Tab 1

        btnTab1.setOnClickListener { updateTabStyles(btnTab1); scrollTab1.visibility = android.view.View.VISIBLE; scrollTab2.visibility = android.view.View.GONE; scrollTab3.visibility = android.view.View.GONE }
        btnTab2.setOnClickListener { updateTabStyles(btnTab2); scrollTab1.visibility = android.view.View.GONE; scrollTab2.visibility = android.view.View.VISIBLE; scrollTab3.visibility = android.view.View.GONE }
        btnTab3.setOnClickListener { updateTabStyles(btnTab3); scrollTab1.visibility = android.view.View.GONE; scrollTab2.visibility = android.view.View.GONE; scrollTab3.visibility = android.view.View.VISIBLE }

        // Gắn vào giao diện
        contentFrame.addView(scrollTab1)
        contentFrame.addView(scrollTab2)
        contentFrame.addView(scrollTab3)

        rootLayout.addView(headerLayout)
        rootLayout.addView(tabBar)
        rootLayout.addView(contentFrame)
        setContentView(rootLayout)

        scope.launch {
            AppLog.logs.collect { msg ->
                logTextView.append(msg + "\n\n")
                scrollTab3.post { scrollTab3.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
    }

    private fun createCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = createRoundBg("#1C1C24", 32f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, 0, 30) }
            elevation = 8f
        }
    }

    private fun createRoundBg(colorCode: String, radius: Float = 24f): GradientDrawable {
        return GradientDrawable().apply { setColor(Color.parseColor(colorCode)); cornerRadius = radius }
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
                text = "⏳ ${String.format("%02d:%02d", obj.getInt("sh"), obj.getInt("sm"))}   ➡️   ${String.format("%02d:%02d", obj.getInt("eh"), obj.getInt("em"))}"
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
                text = "XÓA"; setTextColor(Color.WHITE); textSize = 12f; background = createRoundBg("#424242", 16f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90)
                setOnClickListener { timeRanges.removeAt(i); renderTimeRanges() }
            }
            row.addView(tvTime); row.addView(btnDel); rangesContainer.addView(row)
        }
    }

    private fun renderApps() {
        appsContainer.removeAllViews()
        val pm = packageManager
        
        scope.launch(Dispatchers.IO) {
            val appList = selectedApps.toList()
            val renderedViews = mutableListOf<android.view.View>()
            
            for (pkg in appList) {
                var appName = pkg; var appIcon: Drawable? = null
                try { val info = pm.getApplicationInfo(pkg, 0); appName = pm.getApplicationLabel(info).toString(); appIcon = pm.getApplicationIcon(info) } catch (e: Exception) {}
                
                withContext(Dispatchers.Main) {
                    val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 15, 0, 15) }
                    val ivIcon = ImageView(this@MainActivity).apply { if (appIcon != null) setImageDrawable(appIcon); layoutParams = LinearLayout.LayoutParams(80, 80).apply { setMargins(0, 0, 20, 0) } }
                    val tvApp = TextView(this@MainActivity).apply { text = appName; setTextColor(Color.parseColor("#29B6F6")); textSize = 15f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
                    val btnDel = Button(this@MainActivity).apply {
                        text = "XÓA"; setTextColor(Color.WHITE); textSize = 12f; background = createRoundBg("#424242", 16f)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 90)
                        setOnClickListener { selectedApps.remove(pkg); prefs.edit().putStringSet("allowed_apps", selectedApps).apply(); renderApps() }
                    }
                    row.addView(ivIcon); row.addView(tvApp); row.addView(btnDel)
                    appsContainer.addView(row)
                }
            }
        }
    }

    private fun showAddAppDialog() {
        Toast.makeText(this, "Đang tải danh sách App...", Toast.LENGTH_SHORT).show()
        
        scope.launch(Dispatchers.IO) {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
            val apps = pm.queryIntentActivities(intent, 0)
            
            // Xử lý danh sách App ở luồng nền
            val appData = apps.map { 
                Triple(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.loadIcon(pm)) 
            }.sortedBy { it.first.lowercase() }
            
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

                    val cb = android.widget.CheckBox(this@MainActivity).apply {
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
                    .setTitle("Chọn APP")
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

    override fun onDestroy() {
        super.onDestroy()
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        scope.cancel()
    }

    private fun checkForUpdate() {
        Toast.makeText(this, "Đang kiểm tra máy chủ...", Toast.LENGTH_SHORT).show()
        scope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient()
                val req = Request.Builder().url("https://autoreply-server.vercel.app/api/update").build()
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Không có bản cập nhật nào!", Toast.LENGTH_SHORT).show() }
                    } else {
                        val bodyStr = res.body?.string() ?: ""
                        val json = JSONObject(bodyStr)
                        
                        var currentVersionCode = 1
                        try { currentVersionCode = packageManager.getPackageInfo(packageName, 0).versionCode } catch (e: Exception) {}
                        
                        val remoteVersionCode = json.optInt("versionCode", 1)
                        val remoteVersionName = json.optString("versionName", "1.0")
                        val notes = json.optString("notes", "Không có thông tin mới.")
                        val link = json.optString("url", "")
                        
                        withContext(Dispatchers.Main) {
                            if (remoteVersionCode > currentVersionCode) {
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("🚀 Cập nhật phiên bản $remoteVersionName")
                                    .setMessage(notes)
                                    .setPositiveButton("TẢI VỀ NGAY") { _, _ -> if (link.isNotEmpty()) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                                    .setNegativeButton("ĐỂ SAU", null)
                                    .show()
                            } else {
                                Toast.makeText(this@MainActivity, "App v$currentVersionCode - Server v$remoteVersionCode\nĐã là bản mới nhất!", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "Lỗi kết nối máy chủ!", Toast.LENGTH_SHORT).show() }
            }
        }
    }
}