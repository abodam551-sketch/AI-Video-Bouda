package com.bouda.aivideo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class PollinationsDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String,
    val intervalSeconds: Int,
    val expiresInSeconds: Int
)

internal object PollinationsTokenVault {
    private const val PREFS = "bouda_secure_auth"
    private const val TOKEN = "user_token"
    private const val IV = "user_token_iv"
    private const val ALIAS = "AI_VIDEO_BOUDA_POLLI_TOKEN"

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null)
        if (existing is SecretKey) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    fun save(context: Context, token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(token.toByteArray(StandardCharsets.UTF_8))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(TOKEN, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun read(context: Context): String? {
        return try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val encrypted = prefs.getString(TOKEN, null) ?: return null
            val iv = prefs.getString(IV, null) ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            clear(context)
            null
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}

internal object PollinationsClient {
    suspend fun generateImage(apiKey: String, prompt: String): Bitmap = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode("$prompt, cinematic vertical 9:16 composition, high detail", "UTF-8")
        val url = URL("https://gen.pollinations.ai/image/$encoded?model=flux&width=768&height=1365&nologo=true")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 30000
            connection.readTimeout = 180000
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.setRequestProperty("Accept", "image/*")
            val status = connection.responseCode
            if (status !in 200..299) {
                val body = readBody(connection, status)
                throw IllegalStateException("فشل توليد الصورة (HTTP $status): ${body.take(180)}")
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IllegalStateException("وصل ملف صورة غير صالح من محرك التوليد")
        } finally { connection.disconnect() }
    }

    suspend fun generateVideoFromImage(apiKey: String, bitmap: Bitmap, prompt: String): ByteArray = withContext(Dispatchers.IO) {
        // Upload the generated still image so the video model can use it as its opening frame.
        val imageUrl = uploadImageForVideo(apiKey, bitmap)
        val motionPrompt = "$prompt. Animate the supplied image naturally as the opening frame, preserve its main subject and visual style, add subtle cinematic camera movement, vertical 9:16, no captions or text."
        val encodedPrompt = URLEncoder.encode(motionPrompt, "UTF-8")
        val encodedImage = URLEncoder.encode(imageUrl, "UTF-8")
        val requestUrl = URL("https://gen.pollinations.ai/video/$encodedPrompt?model=bytedance/seedance-2.0-fast&duration=5&image=$encodedImage")
        val connection = requestUrl.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 30000
            connection.readTimeout = 300000
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.setRequestProperty("Accept", "video/mp4, application/json")
            connection.setRequestProperty("Prefer", "respond-async")
            val status = connection.responseCode
            if (status == 202) {
                val jobJson = readBody(connection, status)
                val jobId = JSONObject(jobJson).optString("id")
                if (jobId.isBlank()) throw IllegalStateException("بدأ التوليد لكن لم يصل رقم المهمة")
                return@withContext waitForVideoJob(apiKey, jobId)
            }
            if (status !in 200..299) {
                val error = readBody(connection, status)
                throw IllegalStateException("فشل تحويل الصورة إلى فيديو (HTTP $status): ${error.take(220)}")
            }
            val type = connection.contentType.orEmpty()
            if (type.contains("json", ignoreCase = true)) {
                val json = JSONObject(connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() })
                val jobId = json.optString("id")
                if (jobId.isNotBlank()) return@withContext waitForVideoJob(apiKey, jobId)
                throw IllegalStateException("لم يرجع محرك الفيديو ملف MP4")
            }
            connection.inputStream.use { it.readBytes() }
        } finally { connection.disconnect() }
    }

    private fun uploadImageForVideo(apiKey: String, bitmap: Bitmap): String {
        val imageBytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            out.toByteArray()
        }
        val boundary = "BoudaBoundary${System.currentTimeMillis()}"
        val connection = URL("https://media.pollinations.ai/upload").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 30000
            connection.readTimeout = 60000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.outputStream.use { out ->
                out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"bouda-frame.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                out.write(imageBytes)
                out.write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
            }
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("تعذر تجهيز الصورة للفيديو (HTTP $status): ${readBody(connection, status).take(180)}")
            val responseBody = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val bodyUrl = try { JSONObject(responseBody).optString("url") } catch (_: Exception) { "" }
            val linkHeader = connection.getHeaderField("Link").orEmpty()
            val headerUrl = Regex("<([^>]+)>").find(linkHeader)?.groupValues?.getOrNull(1).orEmpty()
            val imageUrl = bodyUrl.ifBlank { headerUrl }
            if (!imageUrl.startsWith("https://media.pollinations.ai/")) {
                throw IllegalStateException("تم رفع الصورة لكن لم يصل رابط صالح لاستخدامها في الفيديو")
            }
            return imageUrl
        } finally { connection.disconnect() }
    }

    private fun waitForVideoJob(apiKey: String, jobId: String): ByteArray {
        repeat(60) {
            Thread.sleep(5000)
            val statusConnection = URL("https://gen.pollinations.ai/v1/jobs/${URLEncoder.encode(jobId, "UTF-8")}").openConnection() as HttpURLConnection
            val job = try {
                statusConnection.setRequestProperty("Authorization", "Bearer $apiKey")
                statusConnection.connectTimeout = 20000
                statusConnection.readTimeout = 30000
                val status = statusConnection.responseCode
                if (status !in 200..299) throw IllegalStateException("تعذر متابعة إنشاء الفيديو (HTTP $status): ${readBody(statusConnection, status).take(180)}")
                JSONObject(statusConnection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() })
            } finally { statusConnection.disconnect() }
            when (job.optString("status").lowercase()) {
                "succeeded", "completed" -> return downloadVideoResult(apiKey, job.optString("result_url").takeIf { it.isNotBlank() }
                    ?: "https://gen.pollinations.ai/v1/jobs/${URLEncoder.encode(jobId, "UTF-8")}/result")
                "failed", "error" -> throw IllegalStateException("محرك الفيديو لم يتمكن من إنشاء المقطع: ${job.optString("error", "خطأ غير معروف")}")
            }
        }
        throw IllegalStateException("إنشاء الفيديو استغرق وقتاً أطول من المتوقع. حاول مرة أخرى لاحقاً")
    }

    private fun downloadVideoResult(apiKey: String, resultUrl: String): ByteArray {
        val connection = URL(resultUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 30000
            connection.readTimeout = 120000
            if (resultUrl.startsWith("https://gen.pollinations.ai/")) connection.setRequestProperty("Authorization", "Bearer $apiKey")
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("اكتمل التوليد لكن تعذر تنزيل الفيديو (HTTP $status)")
            val bytes = connection.inputStream.use { it.readBytes() }
            if (bytes.isEmpty() || bytes.size < 1000) throw IllegalStateException("ملف الفيديو الناتج غير صالح")
            return bytes
        } finally { connection.disconnect() }
    }

    suspend fun requestDeviceCode(appKey: String): PollinationsDeviceCode = withContext(Dispatchers.IO) {
        val response = postJson(
            "https://enter.pollinations.ai/api/device/code",
            JSONObject().put("client_id", appKey)
        )
        PollinationsDeviceCode(
            deviceCode = response.getString("device_code"),
            userCode = response.getString("user_code"),
            verificationUri = response.optString("verification_uri", "https://enter.pollinations.ai/device"),
            verificationUriComplete = response.optString("verification_uri_complete", response.optString("verification_uri", "https://enter.pollinations.ai/device")),
            intervalSeconds = response.optInt("interval", 5).coerceAtLeast(2),
            expiresInSeconds = response.optInt("expires_in", 1800).coerceAtLeast(60)
        )
    }

    suspend fun pollDeviceToken(deviceCode: String): String? = withContext(Dispatchers.IO) {
        val connection = URL("https://enter.pollinations.ai/api/device/token").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use {
                it.write(JSONObject().put("device_code", deviceCode).toString().toByteArray(StandardCharsets.UTF_8))
            }
            val status = connection.responseCode
            val body = readBody(connection, status)
            val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
            if (status in 200..299) return@withContext json.optString("access_token").takeIf { it.isNotBlank() }
            val error = json.optString("error", "HTTP $status")
            if (error == "authorization_pending" || error == "slow_down") return@withContext null
            throw IllegalStateException("تعذر إكمال الربط: $error")
        } finally {
            connection.disconnect()
        }
    }

    suspend fun generateScript(apiKey: String, prompt: String, category: String, duration: String): String = withContext(Dispatchers.IO) {
        val instruction = "أنشئ سيناريو فيديو عربي احترافي لفكرة: $prompt. نوع المحتوى: $category. المدة المستهدفة: $duration. اكتب عنواناً جذاباً، ثم تعليقاً صوتياً عربياً كاملاً مناسباً للمدة، ثم خمسة مشاهد مرقمة مع وصف بصري واضح لكل مشهد، وحافظ على لغة طبيعية ومناسبة لفيديو عمودي 9:16. أعد النص النهائي فقط دون مقدمات أو ملاحظات تقنية."
        val body = JSONObject()
            .put("model", "openai/gpt-5.4-nano")
            .put("messages", org.json.JSONArray().put(JSONObject().put("role", "user").put("content", instruction)))
            .put("temperature", 0.8)
        val connection = URL("https://gen.pollinations.ai/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 30000
            connection.readTimeout = 120000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
            val status = connection.responseCode
            val responseText = readBody(connection, status)
            if (status !in 200..299) {
                val message = try { JSONObject(responseText).optString("error", responseText) } catch (_: Exception) { responseText }
                throw IllegalStateException("فشل توليد السيناريو (HTTP $status): ${message.take(220)}")
            }
            val result = JSONObject(responseText)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content")
            result.takeIf { it.isNotBlank() } ?: throw IllegalStateException("وصل رد فارغ من محرك التوليد")
        } finally {
            connection.disconnect()
        }
    }

    private fun postJson(url: String, body: JSONObject): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20000
            connection.readTimeout = 30000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
            val status = connection.responseCode
            val response = readBody(connection, status)
            if (status !in 200..299) throw IllegalStateException("تعذر بدء الربط (HTTP $status): ${response.take(180)}")
            return JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun readBody(connection: HttpURLConnection, status: Int): String {
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        return stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: "{}"
    }
}
