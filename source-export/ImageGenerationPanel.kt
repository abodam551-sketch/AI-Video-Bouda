package com.bouda.aivideo

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImageGenerationPanel(context: Context, prompt: String) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var loading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var videoLoading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("أنشئ صورة للمشهد من وصفك") }
    val scope = rememberCoroutineScope()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                val token = PollinationsTokenVault.read(context)
                if (prompt.isBlank()) {
                    message = "اكتب وصف الفيديو أولاً"
                } else if (token.isNullOrBlank()) {
                    message = "اربط حساب Pollinations من الإعدادات أولاً"
                } else {
                    scope.launch {
                        loading = true
                        message = "جارٍ توليد الصورة، قد يستغرق ذلك بعض الوقت..."
                        try {
                            bitmap = PollinationsClient.generateImage(token, prompt)
                            message = "تم إنشاء الصورة بنجاح"
                        } catch (e: Exception) {
                            message = e.message ?: "تعذر توليد الصورة"
                        } finally {
                            loading = false
                        }
                    }
                }
            },
            enabled = !loading && !saving && !videoLoading,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(if (loading) "جارٍ إنشاء الصورة..." else "إنشاء صورة بالذكاء الاصطناعي")
        }

        Text(message, style = MaterialTheme.typography.bodySmall)

        bitmap?.let { generatedBitmap ->
            Image(
                bitmap = generatedBitmap.asImageBitmap(),
                contentDescription = "الصورة المولدة",
                modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 420.dp),
                contentScale = ContentScale.Fit
            )
            Button(
                onClick = {
                    val token = PollinationsTokenVault.read(context)
                    if (token.isNullOrBlank()) {
                        message = "اربط حساب Pollinations من الإعدادات أولاً"
                    } else {
                        scope.launch {
                            videoLoading = true
                            message = "جارٍ تحويل الصورة إلى فيديو... قد تستغرق العملية عدة دقائق"
                            try {
                                val videoBytes = PollinationsClient.generateVideoFromImage(token, generatedBitmap, prompt)
                                val savedVideo = withContext(Dispatchers.IO) { saveGeneratedVideo(context, videoBytes) }
                                message = if (savedVideo != null) "تم إنشاء الفيديو وحفظه في المعرض داخل مجلد Movies/AI Video Bouda" else "تم إنشاء الفيديو لكن تعذر حفظه"
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            } catch (e: Exception) {
                                message = e.message ?: "تعذر تحويل الصورة إلى فيديو"
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            } finally {
                                videoLoading = false
                            }
                        }
                    }
                },
                enabled = !videoLoading && !loading && !saving,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(if (videoLoading) "جارٍ إنشاء الفيديو..." else "تحويل الصورة إلى فيديو")
            }
            Button(
                onClick = {
                    scope.launch {
                        saving = true
                        message = "جارٍ حفظ الصورة..."
                        try {
                            val savedUri = withContext(Dispatchers.IO) {
                                saveGeneratedImage(context, generatedBitmap)
                            }
                            message = if (savedUri != null) "تم حفظ الصورة في معرض الهاتف داخل مجلد AI Video Bouda" else "تعذر حفظ الصورة"
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        } catch (e: Exception) {
                            message = e.message ?: "حدث خطأ أثناء حفظ الصورة"
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled = !saving && !loading && !videoLoading,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(if (saving) "جارٍ الحفظ..." else "حفظ الصورة في المعرض")
            }
        }
    }
}

private fun saveGeneratedImage(context: Context, bitmap: Bitmap): android.net.Uri? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        throw IllegalStateException("حفظ الصور يحتاج Android 10 أو أحدث في هذه النسخة")
    }

    val filename = "AI_Video_Bouda_${System.currentTimeMillis()}.jpg"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AI Video Bouda")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }

    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IllegalStateException("لم يتمكن الهاتف من إنشاء ملف الصورة")

    try {
        resolver.openOutputStream(uri)?.use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output)) {
                throw IllegalStateException("فشل ضغط الصورة للحفظ")
            }
        } ?: throw IllegalStateException("تعذر فتح ملف الصورة")

        val completedValues = ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }
        resolver.update(uri, completedValues, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}


private fun saveGeneratedVideo(context: Context, bytes: ByteArray): android.net.Uri? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        throw IllegalStateException("حفظ الفيديو يحتاج Android 10 أو أحدث في هذه النسخة")
    }
    val filename = "AI_Video_Bouda_${System.currentTimeMillis()}.mp4"
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, filename)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/AI Video Bouda")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IllegalStateException("لم يتمكن الهاتف من إنشاء ملف الفيديو")
    try {
        resolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: throw IllegalStateException("تعذر فتح ملف الفيديو")
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}
