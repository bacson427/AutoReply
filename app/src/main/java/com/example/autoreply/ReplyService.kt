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
    const val SERVER_URL = "https://autoreply-server.vercel.app/api/reply"
    const val LOG_URL = "https://autoreply-server.vercel.app/api/logs"
    const val COOLDOWN_MS = 2_000L
}

object AntiSpamState {
    val lastReplyAt = ConcurrentHashMap<String, Long>()
    val lastMsgHashMap = ConcurrentHashMap<String, Long>()
    val busyNotifiedMap = ConcurrentHashMap<String, Int>()
    val lock = Any()
}

class ReplyService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()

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

        // --- 1. LỆNH ĐIỀU KHIỂN TỪ XA (Remote Control) ---
        val upperText = text.trim().uppercase()
        val isRemoteCommand = upperText == "KIEM_TRA" || upperText == "TAT_ALL" || upperText == "BAT_ALL" || 
                              upperText == "TAT_AI" || upperText == "BAT_AI" || 
                              upperText == "TAT_CHATBOT" || upperText == "BAT_CHATBOT" ||
                              text.startsWith("CHATBOT:", ignoreCase = true) ||
                              text.startsWith("AI:", ignoreCase = true) ||
                              text.startsWith("PROMPT_AI:", ignoreCase = true) ||
                              text.startsWith("YES_NAME:", ignoreCase = true) || text.startsWith("YES NAME:", ignoreCase = true) ||
                              text.startsWith("NO_NAME:", ignoreCase = true) || text.startsWith("NO NAME:", ignoreCase = true) ||
                              text.startsWith("TEN:", ignoreCase = true)
                              
        if (isRemoteCommand) {
            if (title.contains("Sơn", ignoreCase = true) || title.contains("Son", ignoreCase = true)) {
                var replyMessage = ""
                val defaultBusyMsg = "Xin lỗi, tôi đang bận có gì liên hệ lại sau!\nBạn có thể liên hệ với tôi theo:\n- Nguyễn Bắc Sơn\n- Phone: +84 34 743 2736\n- Gmail: bacson20062007@gmail.com\n- Website: nguyenbacson.io.vn\n\n(Đây là Bot tự động trả lời)"
                val defaultPrompt = "Bạn là Sơn, sinh viên 19 tuổi, đang nhắn tin với bạn bè thân thiết. Trả lời bằng tiếng Việt, cực kỳ ngắn gọn (1 câu), tự nhiên, thân mật. Xưng \"t\" hoặc \"tui\", gọi bạn là \"m\" hoặc \"ông/bà\". KHÔNG dùng các câu xã giao kiểu trợ lý ảo. Không xưng là AI. Không dùng markdown."

                when {
                    upperText == "KIEM_TRA" -> {
                        val mSt = if (prefs.getBoolean("master_on", true)) "BẬT" else "TẮT"
                        val aSt = if (prefs.getBoolean("ai_on", true)) "BẬT" else "TẮT"
                        val cSt = if (prefs.getBoolean("manual_busy_on", false)) "BẬT" else "TẮT"
                        val curMsg = prefs.getString("busy_msg", defaultBusyMsg)
                        val curPrompt = prefs.getString("ai_prompt", defaultPrompt)
                        val curYes = prefs.getString("yes_name", "")?.ifEmpty { "Tất cả" } ?: "Tất cả"
                        val curNo = prefs.getString("no_name", "")?.ifEmpty { "Không có" } ?: "Không có"
                        
                        replyMessage = "📊 HỆ THỐNG AUTO REPLY\n[ALL: $mSt] | [AI: $aSt] | [CHATBOT: $cSt]\n👤 YES NAME: $curYes\n🚫 NO NAME: $curNo\n\n📝 CHATBOT:\n$curMsg\n\n🧠 AI:\n$curPrompt"
                    }
                    text.startsWith("YES_NAME:", ignoreCase = true) || text.startsWith("YES NAME:", ignoreCase = true) || text.startsWith("TEN:", ignoreCase = true) -> {
                        val newNames = text.substringAfter(":").trim()
                        prefs.edit().putString("yes_name", newNames).apply()
                        replyMessage = "✅ Đã đổi YES_NAME thành:\n${newNames.ifEmpty { "Tất cả" }}"
                    }
                    text.startsWith("NO_NAME:", ignoreCase = true) || text.startsWith("NO NAME:", ignoreCase = true) -> {
                        val newNames = text.substringAfter(":").trim()
                        prefs.edit().putString("no_name", newNames).apply()
                        replyMessage = "✅ Đã đổi NO_NAME thành:\n${newNames.ifEmpty { "Không có" }}"
                    }
                    text.startsWith("CHATBOT:", ignoreCase = true) -> {
                        val newMsg = text.substringAfter(":").trim()
                        if (newMsg.isNotEmpty()) {
                            prefs.edit().putString("busy_msg", newMsg).apply()
                            replyMessage = "✅ Đã đổi nội dung CHATBOT thành:\n$newMsg"
                        }
                    }
                    text.startsWith("AI:", ignoreCase = true) || text.startsWith("PROMPT_AI:", ignoreCase = true) -> {
                        val newPrompt = text.substringAfter(":").trim()
                        if (newPrompt.isNotEmpty()) {
                            prefs.edit().putString("ai_prompt", newPrompt).apply()
                            replyMessage = "✅ Đã đổi Prompt AI thành:\n$newPrompt"
                        }
                    }
                    upperText == "BAT_ALL" -> {
                        prefs.edit().putBoolean("master_on", true).putBoolean("ai_on", true).putBoolean("manual_busy_on", false).apply()
                        replyMessage = "✅ Đã BẬT ALL\n[ALL: BẬT] | [AI: BẬT] | [CHATBOT: TẮT]" 
                    }
                    upperText == "TAT_ALL" -> {
                        prefs.edit().putBoolean("master_on", false).putBoolean("ai_on", false).putBoolean("manual_busy_on", false).apply()
                        replyMessage = "✅ Đã TẮT ALL\n[ALL: TẮT] | [AI: TẮT] | [CHATBOT: TẮT]" 
                    }
                    upperText == "BAT_AI" -> {
                        prefs.edit().putBoolean("master_on", true).putBoolean("ai_on", true).putBoolean("manual_busy_on", false).apply()
                        replyMessage = "✅ Đã BẬT AI\n[ALL: BẬT] | [AI: BẬT] | [CHATBOT: TẮT]" 
                    }
                    upperText == "TAT_AI" -> {
                        prefs.edit().putBoolean("ai_on", false).apply()
                        val mSt = if (prefs.getBoolean("master_on", true)) "BẬT" else "TẮT"
                        val cSt = if (prefs.getBoolean("manual_busy_on", false)) "BẬT" else "TẮT"
                        replyMessage = "✅ Đã TẮT AI\n[ALL: $mSt] | [AI: TẮT] | [CHATBOT: $cSt]" 
                    }
                    upperText == "BAT_CHATBOT" -> {
                        prefs.edit().putBoolean("master_on", true).putBoolean("manual_busy_on", true).putLong("manual_busy_time", System.currentTimeMillis()).putBoolean("ai_on", false).apply()
                        replyMessage = "✅ Đã BẬT CHATBOT\n[ALL: BẬT] | [AI: TẮT] | [CHATBOT: BẬT]" 
                    }
                    upperText == "TAT_CHATBOT" -> {
                        prefs.edit().putBoolean("manual_busy_on", false).apply()
                        val mSt = if (prefs.getBoolean("master_on", true)) "BẬT" else "TẮT"
                        val aSt = if (prefs.getBoolean("ai_on", true)) "BẬT" else "TẮT"
                        replyMessage = "✅ Đã TẮT CHATBOT\n[ALL: $mSt] | [AI: $aSt] | [CHATBOT: TẮT]" 
                    }
                }

                if (replyMessage.isNotEmpty()) {
                    AppLog.add(this@ReplyService, "🛠️", "LỆNH TỪ XA", text)
                    if (action != null) sendReply(action, replyMessage)
                    return
                }
            }
        }

        // --- 2. KIỂM TRA CÔNG TẮC MASTER VÀ APP HỖ TRỢ ---
        if (!prefs.getBoolean("master_on", true)) return
        val allowedApps = prefs.getStringSet("allowed_apps", setOf("com.facebook.orca", "org.telegram.messenger", "com.discord", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill")) ?: setOf()
        if (sbn.packageName !in allowedApps) return

        // 1. Kiểm tra NO_NAME (Chặn người có tên trong danh sách)
        val noNameStr = prefs.getString("no_name", "") ?: ""
        if (noNameStr.isNotBlank()) {
            val keywords = noNameStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (keywords.any { kw -> title.contains(kw, ignoreCase = true) }) {
                AppLog.add(this@ReplyService, "🚫", "NO_NAME Chặn", "$title - $text")
                sendLogToServer("CHẶN_NO_NAME", title, text)
                return
            }
        }

        // 2. Kiểm tra YES_NAME (Chỉ rep người có tên trong danh sách)
        val yesNameStr = prefs.getString("yes_name", "") ?: prefs.getString("allow_names", "") ?: ""
        if (yesNameStr.isNotBlank()) {
            val keywords = yesNameStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (!keywords.any { kw -> title.contains(kw, ignoreCase = true) }) {
                AppLog.add(this@ReplyService, "⚙️", "YES_NAME Bỏ qua", "$title - $text")
                sendLogToServer("BỎ_QUA_YES_NAME", title, text)
                return
            }
        }

        val isAiEnabled = prefs.getBoolean("ai_on", true)
        val isManualBusy = prefs.getBoolean("manual_busy_on", false)
        val defaultBusyMsg = "Xin lỗi, tôi đang bận có gì liên hệ lại sau!\nBạn có thể liên hệ với tôi theo:\n- Nguyễn Bắc Sơn\n- Phone: +84 34 743 2736\n- Gmail: bacson20062007@gmail.com\n- Website: nguyenbacson.io.vn\n\n(Đây là Bot tự động trả lời)"
        val customBusyMessage = prefs.getString("busy_msg", defaultBusyMsg) ?: defaultBusyMsg
        val defaultRanges = "[{\"sh\":0,\"sm\":0,\"eh\":6,\"em\":35},{\"sh\":7,\"sm\":0,\"eh\":11,\"em\":0},{\"sh\":13,\"sm\":0,\"eh\":17,\"em\":30}]"
        val rangesJson = prefs.getString("busy_ranges", defaultRanges) ?: defaultRanges

        // Chặn vòng lặp spam của lệnh
        if (text.contains("Bot tự động trả lời", ignoreCase = true) || text.contains("✅ Đã", ignoreCase = true) || text.contains("[ALL:", ignoreCase = true) || text.contains("📊 HỆ THỐNG", ignoreCase = true)) return
        
        // Nếu là tin mình gửi, lưu vào history nhưng không gọi Auto Reply
        val ownText = when {
            text.startsWith("Bạn:") -> text.removePrefix("Bạn:").trim()
            text.startsWith("You:") -> text.removePrefix("You:").trim()
            text.startsWith("Nguyễn Bắc Sơn:") -> text.removePrefix("Nguyễn Bắc Sơn:").trim()
            text.startsWith("Nguyen Bac Son:") -> text.removePrefix("Nguyen Bac Son:").trim()
            text.startsWith("bacson427:") -> text.removePrefix("bacson427:").trim()
            text.startsWith("Sơn:") -> text.removePrefix("Sơn:").trim()
            text.startsWith("Son:") -> text.removePrefix("Son:").trim()
            else -> null
        }
        
        if (ownText != null) {
            if (ownText.isNotEmpty()) {
                scope.launch { sendLogToServer("TỰ_NHẮN", title, ownText) }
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

        synchronized(AntiSpamState.lock) {
            val now = System.currentTimeMillis()
            val key = title 
            val msgHash = "${title}_${text}".hashCode().toLong()
            val lastMsgHash = AntiSpamState.lastMsgHashMap[key] ?: 0L
            val lastTime = AntiSpamState.lastReplyAt[key] ?: 0L

            if (now - lastTime < Config.COOLDOWN_MS) return
            if (msgHash == lastMsgHash && (now - lastTime < 5_000L)) return

            if (sessionCode != -1) {
                if (AntiSpamState.busyNotifiedMap[title] == sessionCode) return
                AntiSpamState.busyNotifiedMap[title] = sessionCode 
            }

            AntiSpamState.lastReplyAt[key] = now
            AntiSpamState.lastMsgHashMap[key] = msgHash
        }

        AppLog.add(this@ReplyService, "📩", "Nhận từ $title", text)

        scope.launch {
            if (sessionCode == -1) {
                if (isAiEnabled) {
                    val reply = fetchReply(title, text)
                    if (reply != null) {
                        sendReply(action, reply)
                        AppLog.add(this@ReplyService, "🤖", "Trả lời AI cho $title", reply)
                        sendLogToServer("BOT_AI", title, text, reply)
                    }
                } else {
                    AppLog.add(this@ReplyService, "⚙️", "Bỏ qua $title", "Đang giờ rảnh và đã tắt AI")
                    sendLogToServer("BỎ_QUA", title, text)
                }
                return@launch
            }

            if (customBusyMessage.isNotBlank()) {
                sendReply(action, customBusyMessage)
                AppLog.add(this@ReplyService, "🤖", "Báo bận cho $title", customBusyMessage)
                sendLogToServer("BÁO_BẬN", title, text, customBusyMessage)
            }
        }
    }

    private fun sendLogToServer(type: String, sender: String, message: String, reply: String = "") {
        try {
            val jsonStr = JSONObject()
                .put("type", type)
                .put("sender", sender)
                .put("message", message)
                .put("reply", reply)
                .toString()
                
            val req = Request.Builder().url(Config.LOG_URL).addHeader("x-bot-secret", BuildConfig.BOT_SECRET)
                .post(jsonStr.toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().close()
        } catch (e: Exception) {}
    }

    private fun fetchReply(sender: String, text: String): String? {
        return try {
            val prefs = getSharedPreferences("AutoReplyPrefs", Context.MODE_PRIVATE)
            val customPrompt = prefs.getString("ai_prompt", "") ?: ""

            val json = JSONObject()
                .put("sender", sender)
                .put("text", text)
                .put("prompt", customPrompt)
                .toString()

            val req = Request.Builder().url(Config.SERVER_URL).addHeader("x-bot-secret", BuildConfig.BOT_SECRET)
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