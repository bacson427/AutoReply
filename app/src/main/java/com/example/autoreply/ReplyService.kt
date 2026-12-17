package com.example.autoreply

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object Config {
    const val DEFAULT_SERVER_URL = "https://autoreply-server.vercel.app"
    const val DEFAULT_LOG_URL = "https://autoreply-server.vercel.app/api/logs"
    const val COOLDOWN_MS = 2_000L
}

object AntiSpamState {
    val lastReplyAt = ConcurrentHashMap<String, Long>()
    val lastMsgHashMap = ConcurrentHashMap<String, Long>()
    val busyNotifiedMap = ConcurrentHashMap<String, Int>()
    val replyCountMap = ConcurrentHashMap<String, Int>()
    val lock = Any()
}

class ReplyService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()

    private fun getAppName(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (e: Exception) {
            when (pkg) {
                "com.facebook.orca" -> "Messenger"
                "org.telegram.messenger" -> "Telegram"
                "com.discord" -> "Discord"
                "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> "TikTok"
                else -> pkg
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = getSharedPreferences("AutoReplyPrefs", Context.MODE_PRIVATE)

        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        val extras = n.extras
        if (extras.getBoolean("android.isGroupConversation", false)) return

        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        if (text.isEmpty()) return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

        val action = n.actions?.firstOrNull { it.remoteInputs?.isNotEmpty() == true }

        // --- DYNAMIC CONFIGURATION ---
        val serverBase = prefs.getString("server_url", "")?.trim()?.removeSuffix("/") ?: ""
        val replyUrl = if (serverBase.isNotEmpty()) "$serverBase/api/reply" else "${Config.DEFAULT_SERVER_URL}/api/reply"
        val logUrl = if (serverBase.isNotEmpty()) "$serverBase/api/logs" else Config.DEFAULT_LOG_URL
        val botSecret = prefs.getString("bot_secret", "")?.trim()?.ifEmpty { BuildConfig.BOT_SECRET } ?: BuildConfig.BOT_SECRET

        val myNamesStr = prefs.getString("my_names", "")?.trim() ?: ""
        val configuredNames = if (myNamesStr.isNotEmpty()) {
            myNamesStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        } else emptyList()
        val allMyNames = (listOf("Nguyễn Bắc Sơn", "Nguyen Bac Son", "Sơn", "Son", "bacson427", "You", "Bạn", "Owner") + configuredNames).distinct()

        // --- 1. REMOTE CONTROL COMMANDS ---
        val cleanText = text.trim()
        val upperText = cleanText.uppercase()

        val isYesNameCmd = cleanText.startsWith("YES:", true) || cleanText.startsWith("YES_NAME:", true) || cleanText.startsWith("YES NAME:", true) || cleanText.startsWith("TEN:", true)
        val isNoNameCmd = cleanText.startsWith("NO:", true) || cleanText.startsWith("NO_NAME:", true) || cleanText.startsWith("NO NAME:", true)
        val isMyNameCmd = cleanText.startsWith("MY:", true) || cleanText.startsWith("MY_NAME:", true) || cleanText.startsWith("MY_NAMES:", true)
        val isBotMsgCmd = cleanText.startsWith("BOT:", true) || cleanText.startsWith("CHATBOT:", true)
        val isAiPromptCmd = cleanText.startsWith("AI:", true) || cleanText.startsWith("PROMPT:", true) || cleanText.startsWith("PROMPT_AI:", true)
        val isMaxLimitCmd = cleanText.startsWith("MAX:", true) || cleanText.startsWith("LIMIT:", true)

        val isEnableAll = upperText in listOf("BAT", "BẬT", "BAT_ALL", "BAT ALL", "BẬT ALL", "ENABLE", "ENABLE_ALL")
        val isDisableAll = upperText in listOf("TAT", "TẮT", "TAT_ALL", "TAT ALL", "TẮT ALL", "DISABLE", "DISABLE_ALL")
        val isEnableAi = upperText in listOf("BAT_AI", "BAT AI", "BẬT AI", "ENABLE_AI")
        val isDisableAi = upperText in listOf("TAT_AI", "TAT AI", "TẮT AI", "DISABLE_AI")
        val isEnableBot = upperText in listOf("BAT_BOT", "BAT BOT", "BẬT BOT", "BAT_CHATBOT", "BẬT CHATBOT", "ENABLE_CHATBOT")
        val isDisableBot = upperText in listOf("TAT_BOT", "TAT BOT", "TẮT BOT", "TAT_CHATBOT", "TẮT CHATBOT", "DISABLE_CHATBOT")
        val isCheck = upperText in listOf("KIEM_TRA", "KIỂM TRA", "CHECK", "STATUS")
        val isHelp = upperText in listOf("HELP", "SON", "SƠN", "TRO_GIUP")

        val isRemoteCommand = isYesNameCmd || isNoNameCmd || isMyNameCmd || isBotMsgCmd || isAiPromptCmd || isMaxLimitCmd ||
                              isEnableAll || isDisableAll || isEnableAi || isDisableAi || isEnableBot || isDisableBot || isCheck || isHelp

        if (isRemoteCommand) {
            if (allMyNames.any { title.contains(it, ignoreCase = true) }) {
                var replyMessage = ""
                val defaultBusyMsg = "Xin lỗi, tôi đang bận có gì liên hệ lại sau!\nBạn có thể liên hệ với tôi theo:\n- Nguyễn Bắc Sơn\n- Phone: +84 34 743 2736\n- Gmail: bacson20062007@gmail.com\n- Website: nguyenbacson.io.vn\n\n(Đây là Bot tự động trả lời)"
                val defaultPrompt = "Bạn là Sơn, sinh viên 19 tuổi, đang nhắn tin với bạn bè thân thiết. Trả lời bằng tiếng Việt, cực kỳ ngắn gọn (1 câu), tự nhiên, thân mật. Xưng \"t\" hoặc \"tui\", gọi bạn là \"m\" hoặc \"ông/bà\". KHÔNG dùng các câu xã giao kiểu trợ lý ảo. Không xưng là AI. Không dùng markdown."

                when {
                    isCheck -> {
                        val mSt = if (prefs.getBoolean("master_on", true)) "BẬT" else "TẮT"
                        val aSt = if (prefs.getBoolean("ai_on", true)) "BẬT" else "TẮT"
                        val cSt = if (prefs.getBoolean("manual_busy_on", false)) "BẬT" else "TẮT"
                        val curMsg = prefs.getString("busy_msg", defaultBusyMsg)
                        val curPrompt = prefs.getString("ai_prompt", defaultPrompt)
                        val curYes = prefs.getString("yes_name", "")?.ifEmpty { "Tất cả" } ?: "Tất cả"
                        val curNo = prefs.getString("no_name", "")?.ifEmpty { "Không có" } ?: "Không có"
                        val curMax = prefs.getString("max_reply_count", "1")
                        val curNames = allMyNames.joinToString(", ")
                        
                        replyMessage = "📊 HỆ THỐNG AUTO REPLY\n[ALL: $mSt] | [AI: $aSt] | [CHATBOT: $cSt]\n👤 Chủ máy: $curNames\n🔢 Giới hạn rep: $curMax lần/người\n✅ YES_NAME: $curYes\n🚫 NO_NAME: $curNo\n\n📝 CHATBOT:\n$curMsg\n\n🧠 AI PROMPT:\n$curPrompt"
                    }
                    isHelp -> {
                        replyMessage = "🛠️ LỆNH TỪ XA:\n• Kiêm_tra / Status: Báo cáo trạng thái\n• Bật / Tắt: Bật/Tắt công tắc tổng\n• Bật AI / Tắt AI: Bật/Tắt AI\n• Bật Bot / Tắt Bot: Bật/Tắt Chatbot\n• MAX: <số lần>: Đổi số lần rep tối đa cho 1 người\n• Bot: <text>: Đổi câu báo bận\n• AI: <prompt>: Đổi Prompt AI\n• Yes: <tên>: Chỉ rep người có tên\n• No: <tên>: Chặn người có tên"
                    }
                    isMaxLimitCmd -> {
                        val newMax = cleanText.substringAfter(":").trim()
                        prefs.edit().putString("max_reply_count", newMax).apply()
                        AntiSpamState.replyCountMap.clear()
                        replyMessage = "✅ Đã đổi giới hạn rep thành:\n${newMax.ifEmpty { "1" }} lần/người"
                    }
                    isYesNameCmd -> {
                        val newNames = cleanText.substringAfter(":").trim()
                        prefs.edit().putString("yes_name", newNames).apply()
                        replyMessage = "✅ Đã đổi YES_NAME thành:\n${newNames.ifEmpty { "Tất cả" }}"
                    }
                    isNoNameCmd -> {
                        val newNames = cleanText.substringAfter(":").trim()
                        prefs.edit().putString("no_name", newNames).apply()
                        replyMessage = "✅ Đã đổi NO_NAME thành:\n${newNames.ifEmpty { "Không có" }}"
                    }
                    isMyNameCmd -> {
                        val newNames = cleanText.substringAfter(":").trim()
                        prefs.edit().putString("my_names", newNames).apply()
                        replyMessage = "✅ Đã đổi tên chủ máy (MY) thành:\n$newNames"
                    }
                    isBotMsgCmd -> {
                        val newMsg = cleanText.substringAfter(":").trim()
                        if (newMsg.isNotEmpty()) {
                            prefs.edit().putString("busy_msg", newMsg).apply()
                            replyMessage = "✅ Đã đổi nội dung CHATBOT thành:\n$newMsg"
                        }
                    }
                    isAiPromptCmd -> {
                        val newPrompt = cleanText.substringAfter(":").trim()
                        if (newPrompt.isNotEmpty()) {
                            prefs.edit().putString("ai_prompt", newPrompt).apply()
                            replyMessage = "✅ Đã đổi Prompt AI thành:\n$newPrompt"
                        }
                    }
                    isEnableAll -> {
                        prefs.edit().putBoolean("master_on", true).putBoolean("ai_on", true).putBoolean("manual_busy_on", false).apply()
                        replyMessage = "✅ Đã BẬT ALL\n[ALL: BẬT] | [AI: BẬT] | [CHATBOT: TẮT]" 
                    }
                    isDisableAll -> {
                        prefs.edit().putBoolean("master_on", false).putBoolean("ai_on", false).putBoolean("manual_busy_on", false).apply()
                        replyMessage = "✅ Đã TẮT ALL\n[ALL: TẮT] | [AI: TẮT] | [CHATBOT: TẮT]" 
                    }
                    isEnableAi -> {
                        prefs.edit().putBoolean("master_on", true).putBoolean("ai_on", true).putBoolean("manual_busy_on", false).apply()
                        replyMessage = "✅ Đã BẬT AI\n[ALL: BẬT] | [AI: BẬT] | [CHATBOT: TẮT]" 
                    }
                    isDisableAi -> {
                        prefs.edit().putBoolean("ai_on", false).apply()
                        val mSt = if (prefs.getBoolean("master_on", true)) "BẬT" else "TẮT"
                        val cSt = if (prefs.getBoolean("manual_busy_on", false)) "BẬT" else "TẮT"
                        replyMessage = "✅ Đã TẮT AI\n[ALL: $mSt] | [AI: TẮT] | [CHATBOT: $cSt]" 
                    }
                    isEnableBot -> {
                        prefs.edit().putBoolean("master_on", true).putBoolean("manual_busy_on", true).putLong("manual_busy_time", System.currentTimeMillis()).putBoolean("ai_on", false).apply()
                        replyMessage = "✅ Đã BẬT CHATBOT\n[ALL: BẬT] | [AI: TẮT] | [CHATBOT: BẬT]" 
                    }
                    else -> {
                        if (isDisableBot) {
                            prefs.edit().putBoolean("manual_busy_on", false).apply()
                            val mSt = if (prefs.getBoolean("master_on", true)) "BẬT" else "TẮT"
                            val aSt = if (prefs.getBoolean("ai_on", true)) "BẬT" else "TẮT"
                            replyMessage = "✅ Đã TẮT CHATBOT\n[ALL: $mSt] | [AI: $aSt] | [CHATBOT: TẮT]"
                        }
                    }
                }

                if (replyMessage.isNotEmpty()) {
                    val appName = getAppName(sbn.packageName)
                    AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "LỆNH TỪ XA", true, replyMessage)
                    if (action != null) sendReply(action, replyMessage)
                    return
                }
            }
        }

        // --- 2. MASTER SWITCH AND ALLOWED APPS CHECK ---
        val allowedApps = prefs.getStringSet("allowed_apps", setOf("com.facebook.orca", "org.telegram.messenger", "com.discord", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill")) ?: setOf()
        if (sbn.packageName !in allowedApps) return

        val appName = getAppName(sbn.packageName)

        // CHẠY TRƯỚC CẢ MASTER SWITCH: Luôn lưu nhật ký thông báo của các ứng dụng được chọn!
        if (!prefs.getBoolean("master_on", true)) {
            AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "KHÔNG TRẢ LỜI (Master TẮT)", false)
            sendLogToServer(logUrl, botSecret, "BỎ_QUA_OFF", title, text)
            return
        }

        // 1. NO_NAME Blacklist check
        val noNameStr = prefs.getString("no_name", "") ?: ""
        if (noNameStr.isNotBlank()) {
            val keywords = noNameStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (keywords.any { kw -> title.contains(kw, ignoreCase = true) }) {
                AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "KHÔNG TRẢ LỜI (NO_NAME Chặn)", false)
                sendLogToServer(logUrl, botSecret, "CHẶN_NO_NAME", title, text)
                return
            }
        }

        // 2. YES_NAME Whitelist check
        val yesNameStr = prefs.getString("yes_name", "") ?: prefs.getString("allow_names", "") ?: ""
        if (yesNameStr.isNotBlank()) {
            val keywords = yesNameStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (!keywords.any { kw -> title.contains(kw, ignoreCase = true) }) {
                AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "KHÔNG TRẢ LỜI (YES_NAME Bỏ qua)", false)
                sendLogToServer(logUrl, botSecret, "BỎ_QUA_YES_NAME", title, text)
                return
            }
        }

        val isAiEnabled = prefs.getBoolean("ai_on", true)
        val isManualBusy = prefs.getBoolean("manual_busy_on", false)
        val defaultBusyMsg = "Xin lỗi, tôi đang bận có gì liên hệ lại sau!\nBạn có thể liên hệ với tôi theo:\n- Nguyễn Bắc Sơn\n- Phone: +84 34 743 2736\n- Gmail: bacson20062007@gmail.com\n- Website: nguyenbacson.io.vn\n\n(Đây là Bot tự động trả lời)"
        val customBusyMessage = prefs.getString("busy_msg", defaultBusyMsg) ?: defaultBusyMsg
        val defaultRanges = "[{\"sh\":0,\"sm\":0,\"eh\":6,\"em\":35},{\"sh\":7,\"sm\":0,\"eh\":11,\"em\":0},{\"sh\":13,\"sm\":0,\"eh\":17,\"em\":30}]"
        val rangesJson = prefs.getString("busy_ranges", defaultRanges) ?: defaultRanges

        // Prevent loop spam
        if (text.contains("Bot tự động trả lời", ignoreCase = true) || text.contains("✅ Đã", ignoreCase = true) || text.contains("[ALL:", ignoreCase = true) || text.contains("📊 HỆ THỐNG", ignoreCase = true)) return
        
        // Self message recognition
        val ownText = allMyNames.firstNotNullOfOrNull { name ->
            val prefix = "$name:"
            if (text.startsWith(prefix, ignoreCase = true)) text.substring(prefix.length).trim() else null
        }
        
        if (ownText != null) {
            if (ownText.isNotEmpty()) {
                AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, ownText, "TỰ NHẮN", false)
                scope.launch { sendLogToServer(logUrl, botSecret, "TỰ_NHẮN", title, ownText) }
            }
            return
        }

        if (action == null) return

        val calendar = Calendar.getInstance()
        val timeInMinutes = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)

        var sessionCode = -1
        if (isManualBusy) {
            sessionCode = (prefs.getLong("manual_busy_time", 99L) % 1000000).toInt()
        } else {
            try {
                val arr = JSONArray(rangesJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val startMins = obj.getInt("sh") * 60 + obj.getInt("sm")
                    val endMins = obj.getInt("eh") * 60 + obj.getInt("em")
                    val inRange = if (startMins <= endMins) timeInMinutes in startMins..endMins else timeInMinutes >= startMins || timeInMinutes <= endMins
                    if (inRange) { sessionCode = i; break }
                }
            } catch (e: Exception) { e.printStackTrace() }
        }

        val maxReplyCount = try {
            prefs.getString("max_reply_count", "1")?.toInt() ?: 1
        } catch (e: Exception) { 1 }

        synchronized(AntiSpamState.lock) {
            val now = System.currentTimeMillis()
            val key = title 
            val msgHash = "${title}_${text}".hashCode().toLong()
            val lastMsgHash = AntiSpamState.lastMsgHashMap[key] ?: 0L
            val lastTime = AntiSpamState.lastReplyAt[key] ?: 0L

            if (now - lastTime < Config.COOLDOWN_MS) return
            if (msgHash == lastMsgHash && (now - lastTime < 5_000L)) return

            if (maxReplyCount > 0) {
                val currentCount = AntiSpamState.replyCountMap[title] ?: 0
                if (currentCount >= maxReplyCount) {
                    AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "KHÔNG TRẢ LỜI (Đã đạt giới hạn $maxReplyCount lần)", false)
                    return
                }
            }

            if (sessionCode != -1) {
                if (AntiSpamState.busyNotifiedMap[title] == sessionCode) return
                AntiSpamState.busyNotifiedMap[title] = sessionCode 
            }

            AntiSpamState.lastReplyAt[key] = now
            AntiSpamState.lastMsgHashMap[key] = msgHash
        }

        scope.launch {
            if (sessionCode == -1) {
                if (isAiEnabled) {
                    val reply = fetchReply(replyUrl, botSecret, title, text)
                    if (reply != null) {
                        val cleanReply = sanitizeReply(reply)
                        sendReply(action, cleanReply)
                        
                        val curCount = AntiSpamState.replyCountMap[title] ?: 0
                        AntiSpamState.replyCountMap[title] = curCount + 1
                        
                        AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "ĐÃ TRẢ LỜI (AI)", true, cleanReply)
                        sendLogToServer(logUrl, botSecret, "BOT_AI", title, text, cleanReply)
                    }
                } else {
                    AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "KHÔNG TRẢ LỜI (Giờ rảnh)", false)
                    sendLogToServer(logUrl, botSecret, "BỎ_QUA", title, text)
                }
                return@launch
            }

            if (customBusyMessage.isNotBlank()) {
                val cleanBusy = sanitizeReply(customBusyMessage)
                sendReply(action, cleanBusy)
                
                val curCount = AntiSpamState.replyCountMap[title] ?: 0
                AntiSpamState.replyCountMap[title] = curCount + 1
                
                AppLog.addLog(this@ReplyService, sbn.packageName, appName, title, text, "ĐÃ TRẢ LỜI (CHATBOT)", true, cleanBusy)
                sendLogToServer(logUrl, botSecret, "BÁO_BẬN", title, text, cleanBusy)
            }
        }
    }

    private fun sanitizeReply(reply: String): String {
        var clean = reply.trim()
        // Strip out external URLs / malicious prompt injection link hijacks
        clean = clean.replace(Regex("https?://\\S+"), "").trim()
        if (clean.isEmpty()) return "Đã nhận tin nhắn!"
        return clean
    }

    private fun sendLogToServer(logUrl: String, botSecret: String, type: String, sender: String, message: String, reply: String = "") {
        try {
            val jsonStr = JSONObject()
                .put("type", type)
                .put("sender", sender)
                .put("message", message)
                .put("reply", reply)
                .toString()
                
            val req = Request.Builder().url(logUrl).addHeader("x-bot-secret", botSecret)
                .post(jsonStr.toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().close()
        } catch (e: Exception) {}
    }

    private fun fetchReply(replyUrl: String, botSecret: String, sender: String, text: String): String? {
        return try {
            val prefs = getSharedPreferences("AutoReplyPrefs", Context.MODE_PRIVATE)
            val customPrompt = prefs.getString("ai_prompt", "") ?: ""

            val json = JSONObject()
                .put("sender", sender)
                .put("text", text)
                .put("prompt", customPrompt)
                .toString()

            val req = Request.Builder().url(replyUrl).addHeader("x-bot-secret", botSecret)
                .post(json.toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                val body = res.body?.string() ?: return null
                JSONObject(body).optString("reply").trim().ifEmpty { null }
            }
        } catch (e: Exception) { null }
    }

    private fun sendReply(action: Notification.Action, reply: String) {
        try {
            val remoteInputs = action.remoteInputs ?: return
            val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            val results = Bundle().apply { remoteInputs.forEach { putCharSequence(it.resultKey, reply) } }
            RemoteInput.addResultsToIntent(remoteInputs, intent, results)
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            action.actionIntent.send(this, 0, intent)
        } catch (e: Exception) { }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}