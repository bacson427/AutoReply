package com.example.autoreply

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object UrlShortenerManager {
    private const val BASE_URL = "https://autoreply-server.vercel.app"
    private const val PREFS_NAME = "secure_shortener_prefs_v2"
    private const val KEY_ADMIN_KEY = "admin_key"

    private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    private fun securePrefs(context: Context) = EncryptedSharedPreferences.create(
        context,
        PREFS_NAME,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun getAdminKey(context: Context): String = try {
        securePrefs(context).getString(KEY_ADMIN_KEY, "") ?: ""
    } catch (e: Exception) { "" }

    fun saveAdminKey(context: Context, key: String) {
        try { securePrefs(context).edit().putString(KEY_ADMIN_KEY, key.trim()).apply() }
        catch (e: Exception) { }
    }

    data class ShortLink(
        val code: String,
        val url: String,
        val short: String,
        val created: Long,
        val clicks: Int,
        val expires: Long?
    )

    fun shortenUrl(context: Context, longUrl: String, customCode: String?, expiresMs: Long?): Result<ShortLink> {
        val apiKey = getAdminKey(context)
        if (apiKey.isEmpty()) return Result.failure(Exception("Chưa có Admin Key"))

        return try {
            val json = JSONObject().apply {
                put("url", longUrl)
                if (!customCode.isNullOrBlank()) put("code", customCode.lowercase().trim())
                if (expiresMs != null && expiresMs > 0) put("expires", expiresMs)
            }

            val req = Request.Builder()
                .url("$BASE_URL/api/shorten")
                .addHeader("x-api-key", apiKey)
                .addHeader("Content-Type", "application/json")
                .post(json.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { res ->
                val bodyStr = res.body?.string().orEmpty()
                val resJson = JSONObject(if (bodyStr.startsWith("{")) bodyStr else "{}")

                if (res.code == 401) {
                    return Result.failure(Exception("Sai key (401)"))
                }
                if (!res.isSuccessful) {
                    val err = resJson.optString("error", "Lỗi server (${res.code})")
                    return Result.failure(Exception(err))
                }

                val code = resJson.optString("code", "")
                val shortUrl = resJson.optString("short", "https://nguyenbacson.io.vn/$code")
                val url = resJson.optString("url", longUrl)
                val created = resJson.optLong("created", System.currentTimeMillis())
                val clicks = resJson.optInt("clicks", 0)
                val expires = if (resJson.has("expires")) resJson.optLong("expires") else null

                Result.success(ShortLink(code, url, shortUrl, created, clicks, expires))
            }
        } catch (e: Exception) {
            Result.failure(Exception("Lỗi kết nối mạng: ${e.message}"))
        }
    }

    fun getLinks(context: Context): Result<List<ShortLink>> {
        val apiKey = getAdminKey(context)
        if (apiKey.isEmpty()) return Result.failure(Exception("Chưa cài đặt Admin Key"))

        return try {
            val req = Request.Builder()
                .url("$BASE_URL/api/links")
                .addHeader("x-api-key", apiKey)
                .get()
                .build()

            client.newCall(req).execute().use { res ->
                val bodyStr = res.body?.string().orEmpty()
                if (res.code == 401) {
                    return Result.failure(Exception("Sai key (401)"))
                }
                if (!res.isSuccessful) {
                    val resJson = JSONObject(if (bodyStr.startsWith("{")) bodyStr else "{}")
                    val err = resJson.optString("error", "Lỗi server (${res.code})")
                    return Result.failure(Exception(err))
                }

                val arr = JSONArray(if (bodyStr.startsWith("[")) bodyStr else "[]")
                val list = mutableListOf<ShortLink>()
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val code = item.optString("code", "")
                    val url = item.optString("url", "")
                    val shortUrl = "https://nguyenbacson.io.vn/$code"
                    val created = item.optLong("created", 0L)
                    val clicks = item.optInt("clicks", 0)
                    val expires = if (item.has("expires") && !item.isNull("expires")) item.optLong("expires") else null
                    list.add(ShortLink(code, url, shortUrl, created, clicks, expires))
                }
                Result.success(list)
            }
        } catch (e: Exception) {
            Result.failure(Exception("Lỗi kết nối: ${e.message}"))
        }
    }

    fun updateLink(context: Context, code: String, newUrl: String?, expiresMs: Long?): Result<Boolean> {
        val apiKey = getAdminKey(context)
        if (apiKey.isEmpty()) return Result.failure(Exception("Chưa có Admin Key"))

        return try {
            val json = JSONObject().apply {
                if (!newUrl.isNullOrBlank()) put("url", newUrl)
                if (expiresMs != null) put("expires", expiresMs)
            }

            val req = Request.Builder()
                .url("$BASE_URL/api/links?code=$code")
                .addHeader("x-api-key", apiKey)
                .addHeader("Content-Type", "application/json")
                .patch(json.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { res ->
                if (res.code == 401) return Result.failure(Exception("Sai key (401)"))
                if (!res.isSuccessful) {
                    val bodyStr = res.body?.string().orEmpty()
                    val resJson = JSONObject(if (bodyStr.startsWith("{")) bodyStr else "{}")
                    val err = resJson.optString("error", "Lỗi sửa (${res.code})")
                    return Result.failure(Exception(err))
                }
                Result.success(true)
            }
        } catch (e: Exception) {
            Result.failure(Exception("Lỗi mạng: ${e.message}"))
        }
    }

    fun deleteLink(context: Context, code: String): Result<Boolean> {
        val apiKey = getAdminKey(context)
        if (apiKey.isEmpty()) return Result.failure(Exception("Chưa có Admin Key"))

        return try {
            val req = Request.Builder()
                .url("$BASE_URL/api/links?code=$code")
                .addHeader("x-api-key", apiKey)
                .delete()
                .build()

            client.newCall(req).execute().use { res ->
                if (res.code == 401) return Result.failure(Exception("Sai key (401)"))
                if (!res.isSuccessful) {
                    val bodyStr = res.body?.string().orEmpty()
                    val resJson = JSONObject(if (bodyStr.startsWith("{")) bodyStr else "{}")
                    val err = resJson.optString("error", "Lỗi xóa (${res.code})")
                    return Result.failure(Exception(err))
                }
                Result.success(true)
            }
        } catch (e: Exception) {
            Result.failure(Exception("Lỗi mạng: ${e.message}"))
        }
    }
}