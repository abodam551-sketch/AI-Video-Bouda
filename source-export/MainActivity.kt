package com.bouda.aivideo

import android.content.Context
import android.app.Activity
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.content.Intent
import android.net.Uri
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Ink = Color(0xFF10111B)
private val Panel = Color(0xFF1B1D2B)
private val Purple = Color(0xFF9275FF)
private val Muted = Color(0xFFAAABBA)
private data class VideoProject(val id: Long, val prompt: String, val category: String, val duration: String, val script: String, val scenes: List<String>)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { BoudaApp(this) } }
}

private fun loadProjects(context: Context): List<VideoProject> = try {
    val raw = context.getSharedPreferences("bouda_video", Context.MODE_PRIVATE).getString("projects", "[]") ?: "[]"
    val array = JSONArray(raw)
    (0 until array.length()).map { i -> val o = array.getJSONObject(i); VideoProject(o.getLong("id"), o.getString("prompt"), o.getString("category"), o.getString("duration"), o.getString("script"), (0 until o.getJSONArray("scenes").length()).map { j -> o.getJSONArray("scenes").getString(j) }) }.reversed()
} catch (_: Exception) { emptyList() }

private fun saveProjects(context: Context, projects: List<VideoProject>) {
    val array = JSONArray()
    projects.forEach { p -> val scenes = JSONArray(); p.scenes.forEach { scenes.put(it) }; array.put(JSONObject().put("id", p.id).put("prompt", p.prompt).put("category", p.category).put("duration", p.duration).put("script", p.script).put("scenes", scenes)) }
    context.getSharedPreferences("bouda_video", Context.MODE_PRIVATE).edit().putString("projects", array.toString()).apply()
}

private fun buildProject(prompt: String, category: String, duration: String): VideoProject {
    val seconds = duration.substringBefore(' ').toIntOrNull() ?: 30
    val scenes = listOf("افتتاحية جذابة: لقطة سينمائية تعبّر عن ${prompt.take(90)}", "المشهد الأول: تقديم الفكرة بصرياً مع حركة كاميرا هادئة", "المشهد الثاني: لقطة تفصيلية تدعم الرسالة مع انتقال ناعم", "المشهد الثالث: تصاعد بصري ومعلومة أو لحظة مؤثرة", "الخاتمة: رسالة مختصرة وعبارة ختامية على الشاشة")
    val script = "العنوان المقترح: ${prompt.take(55)}\nالتصنيف: $category | المدة: $duration\n\nالتعليق الصوتي المقترح:\n${prompt.trim()}\n\nابدأ بجملة تشد الانتباه، ثم اشرح الفكرة بلغة عربية واضحة، واختم برسالة قصيرة مؤثرة.\n\nملاحظة: هذا مخطط أولي محلي وليس ملف فيديو مولداً. المدة المستهدفة $seconds ثانية."
    return VideoProject(System.currentTimeMillis(), prompt, category, duration, script, scenes)
}

@Composable
fun BoudaApp(context: Context) {
    var prompt by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("متنوع") }
    var duration by remember { mutableStateOf("30 ثانية") }
    var dailyIdeas by remember { mutableStateOf(true) }
    var page by remember { mutableStateOf("create") }
    var notice by remember { mutableStateOf("اكتب فكرتك لإنشاء مخطط فيديو") }
    var projects by remember { mutableStateOf(loadProjects(context)) }
    var selected by remember { mutableStateOf<VideoProject?>(null) }
    var voiceStatus by remember { mutableStateOf("معاينة الصوت العربي متاحة حسب الأصوات المثبتة على جهازك") }
    var isGenerating by remember { mutableStateOf(false) }
    var isConnecting by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }
    var apiConnected by remember { mutableStateOf(PollinationsTokenVault.read(context) != null) }
    var authMessage by remember { mutableStateOf("اربط حساب Pollinations لتفعيل التوليد بالذكاء الاصطناعي") }
    var pendingDevice by remember { mutableStateOf<PollinationsDeviceCode?>(null) }
    val scope = rememberCoroutineScope()
    val tts = remember { TextToSpeech(context) { status ->
        voiceStatus = if (status == TextToSpeech.SUCCESS) "محرك تحويل النص إلى كلام جاهز" else "تعذر تشغيل محرك الصوت على هذا الجهاز"
    } }
    DisposableEffect(tts) { onDispose { tts.stop(); tts.shutdown() } }
    val categories = listOf("ديني", "أغاني", "رياضي", "تحفيزي", "قصص", "متنوع")
    val durations = listOf("15 ثانية", "30 ثانية", "60 ثانية", "90 ثانية")
    val ideas = listOf("قصة قصيرة عن الأمل بعد الفشل", "رسالة تحفيزية عن تحقيق الأحلام", "معلومة رياضية غير متوقعة", "قصة إنسانية عن مساعدة الآخرين", "تأمل قصير عن الامتنان")

    MaterialTheme(colorScheme = darkColorScheme(background = Ink, surface = Panel, primary = Purple, onBackground = Color.White, onSurface = Color.White)) {
        Scaffold(containerColor = Ink, bottomBar = {
            NavigationBar(containerColor = Panel) {
                NavigationBarItem(selected = page == "create", onClick = { page = "create"; selected = null }, icon = { Icon(Icons.Default.AutoAwesome, null) }, label = { Text("إنشاء") })
                NavigationBarItem(selected = page == "library", onClick = { page = "library"; selected = null; projects = loadProjects(context) }, icon = { Icon(Icons.Default.VideoLibrary, null) }, label = { Text("مكتبتي") })
                NavigationBarItem(selected = page == "settings", onClick = { page = "settings"; selected = null }, icon = { Icon(Icons.Default.Tune, null) }, label = { Text("الإعدادات") })
            }
        }) { padding ->
            val screenScroll = rememberScrollState()
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding()
                    .then(if (page == "create" || page == "settings") Modifier.verticalScroll(screenScroll) else Modifier)
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("AI VIDEO BOUDA", color = Purple, fontSize = 23.sp, fontWeight = FontWeight.Black); Text("اصنع إبداعك بكلمة واحدة", color = Muted, fontSize = 13.sp) }
                    Icon(Icons.Default.AutoAwesome, null, tint = Purple, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(10.dp))
                    Icon(Icons.Default.ArrowBack, contentDescription = "خروج", tint = Muted,
                        modifier = Modifier.size(26.dp).clickable { (context as? Activity)?.finish() })
                }
                when (page) {
                    "create" -> {
                        Text("ماذا تريد أن تصنع اليوم؟", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                BasicTextField(value = prompt, onValueChange = { prompt = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp), textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp), decorationBox = { inner -> Box { if (prompt.isEmpty()) Text("مثال: اصنع فيديو تحفيزي عن النجاح بمشاهد سينمائية وصوت عربي...", color = Muted, fontSize = 14.sp); inner() } })
                                Text("اكتب فكرة الفيديو بالتفصيل", color = Muted, fontSize = 11.sp)
                            }
                        }
                        Text("نوع المحتوى", fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { categories.take(3).forEach { FilterChip(selected = category == it, onClick = { category = it }, label = { Text(it) }) } }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { categories.drop(3).forEach { FilterChip(selected = category == it, onClick = { category = it }, label = { Text(it) }) } }
                        Text("مدة الفيديو", fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { durations.forEach { FilterChip(selected = duration == it, onClick = { duration = it }, label = { Text(it, fontSize = 11.sp) }) } }
                        Surface(color = Panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Lightbulb, null, tint = Purple); Spacer(Modifier.width(8.dp)); Column(Modifier.weight(1f)) { Text("أفكار يومية تلقائية", fontWeight = FontWeight.SemiBold); Text("اقتراح فكرة لتبدأ منها", color = Muted, fontSize = 11.sp) }; Switch(checked = dailyIdeas, onCheckedChange = { dailyIdeas = it }) } }
                        if (dailyIdeas) { Text("فكرة مقترحة: ${ideas[(System.currentTimeMillis() / 86400000L % ideas.size).toInt()]}", color = Muted, fontSize = 12.sp, modifier = Modifier.clickable { prompt = ideas[(System.currentTimeMillis() / 86400000L % ideas.size).toInt()] }) }
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = {
                                if (prompt.isBlank()) {
                                    notice = "اكتب فكرة الفيديو أولاً"
                                } else {
                                    val userKey = PollinationsTokenVault.read(context)
                                    if (userKey == null) {
                                        notice = "اربط حساب Pollinations أولاً من صفحة الإعدادات"
                                        page = "settings"
                                    } else {
                                        scope.launch {
                                            isGenerating = true
                                            notice = "جارٍ إنشاء السيناريو بالذكاء الاصطناعي..."
                                            try {
                                                val generated = PollinationsClient.generateScript(userKey, prompt, category, duration)
                                                val base = buildProject(prompt, category, duration)
                                                val sceneLines = generated.lines().filter {
                                                    val line = it.trim()
                                                    line.startsWith("المشهد") || line.startsWith("الافتتاحية") || line.startsWith("الخاتمة") || line.startsWith("5.")
                                                }.take(8)
                                                val project = base.copy(script = generated, scenes = sceneLines.ifEmpty { base.scenes })
                                                projects = listOf(project) + projects
                                                saveProjects(context, projects)
                                                selected = project
                                                page = "detail"
                                                notice = "تم إنشاء السيناريو بالذكاء الاصطناعي وحفظه في مكتبتك"
                                            } catch (e: Exception) {
                                                notice = e.message ?: "تعذر الاتصال بمحرك التوليد"
                                            } finally {
                                                isGenerating = false
                                            }
                                        }
                                    }
                                }
                            },
                            enabled = !isGenerating,
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (isGenerating) "جارٍ التوليد..." else "إنشاء السيناريو بالذكاء الاصطناعي", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Text(notice, color = Muted, fontSize = 12.sp)
                        Surface(color = Panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("توليد صورة تجريبية للمشهد", fontWeight = FontWeight.Bold)
                                ImageGenerationPanel(context, prompt)
                            }
                        }
                    }
                    "library" -> {
                        Text("مكتبتي", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        if (projects.isEmpty()) Text("لا توجد مشاريع بعد. ابدأ بإنشاء مخطط فيديو.", color = Muted)
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) { items(projects, key = { it.id }) { p -> Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { selected = p; page = "detail" }) { Column(Modifier.padding(14.dp)) { Text(p.prompt, fontWeight = FontWeight.SemiBold, maxLines = 2); Text("${p.category} • ${p.duration}", color = Muted, fontSize = 12.sp); Text("فتح المخطط ←", color = Purple, fontSize = 12.sp) } } } }
                    }
                    "settings" -> {
                        Text("الإعدادات", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("إعدادات المشروع", fontWeight = FontWeight.Bold)
                                Text("اتجاه الفيديو المستهدف: عمودي 9:16", color = Muted)
                                Text("لغة السيناريو والتعليق الصوتي: العربية", color = Muted)
                                Text("المشاريع محفوظة محلياً على هذا الجهاز", color = Muted)
                                Divider()
                                Text("ربط محرك Pollinations AI", fontWeight = FontWeight.Bold)
                                Text(if (apiConnected) "الحساب متصل وجاهز لتوليد السيناريوهات" else "الحساب غير متصل", color = if (apiConnected) Color(0xFF71D69B) else Muted)
                                Text(authMessage, color = Muted, fontSize = 12.sp)
                                if (!apiConnected) {
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                isConnecting = true
                                                authMessage = "جارٍ طلب رمز ربط آمن..."
                                                try {
                                                    val appKey = BuildConfig.POLLINATIONS_APP_KEY
                                                    if (appKey.isBlank()) throw IllegalStateException("مفتاح التطبيق العام غير موجود في إعدادات البناء. تأكد من متغير GitHub: POLLINATIONS_APP_KEY")
                                                    val device = PollinationsClient.requestDeviceCode(appKey)
                                                    pendingDevice = device
                                                    authMessage = "افتح صفحة Pollinations ووافق على الربط، ثم ارجع واضغط تحقق. رمزك: ${device.userCode}"
                                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(device.verificationUriComplete)))
                                                } catch (e: Exception) {
                                                    authMessage = e.message ?: "تعذر بدء الربط"
                                                } finally {
                                                    isConnecting = false
                                                }
                                            }
                                        },
                                        enabled = !isConnecting,
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (isConnecting) "جارٍ الاتصال..." else "ربط حساب Pollinations") }
                                }
                                pendingDevice?.let { device ->
                                    Text("رمز الموافقة: ${device.userCode}", color = Purple, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                    OutlinedButton(onClick = {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(device.verificationUriComplete)))
                                    }, modifier = Modifier.fillMaxWidth()) { Text("فتح صفحة الموافقة") }
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                isVerifying = true
                                                authMessage = "بانتظار موافقتك في Pollinations..."
                                                try {
                                                    val maxAttempts = (device.expiresInSeconds / device.intervalSeconds).coerceAtMost(120)
                                                    var token: String? = null
                                                    for (attempt in 0 until maxAttempts) {
                                                        delay(device.intervalSeconds * 1000L)
                                                        token = PollinationsClient.pollDeviceToken(device.deviceCode)
                                                        if (token != null) break
                                                    }
                                                    val approvedToken = token ?: throw IllegalStateException("لم تصل الموافقة بعد. افتح صفحة الموافقة ثم حاول التحقق مرة أخرى.")
                                                    PollinationsTokenVault.save(context, approvedToken)
                                                    apiConnected = true
                                                    pendingDevice = null
                                                    authMessage = "تم ربط الحساب بأمان. يمكنك الآن إنشاء السيناريوهات."
                                                } catch (e: Exception) {
                                                    authMessage = e.message ?: "تعذر التحقق من الربط"
                                                } finally {
                                                    isVerifying = false
                                                }
                                            }
                                        },
                                        enabled = !isVerifying,
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (isVerifying) "جارٍ التحقق..." else "تحققت من الموافقة - أكمل الربط") }
                                }
                                if (apiConnected) {
                                    OutlinedButton(onClick = {
                                        PollinationsTokenVault.clear(context)
                                        apiConnected = false
                                        pendingDevice = null
                                        authMessage = "تم فصل حساب Pollinations من هذا الجهاز"
                                    }, modifier = Modifier.fillMaxWidth()) { Text("فصل الحساب") }
                                }
                                Divider()
                                Text("المرحلة الحالية: توليد السيناريو العربي عبر Pollinations. توليد الصور والفيديو والصوت والتصدير MP4 ستتم إضافتها واختبارها في المراحل التالية.", color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                    "detail" -> {
                        val p = selected
                        Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.ArrowBack, null, tint = Purple, modifier = Modifier.clickable { page = "library" }); Spacer(Modifier.width(8.dp)); Text("مخطط المشروع", fontWeight = FontWeight.Bold, fontSize = 20.sp) }
                        if (p != null) LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item { Text(p.prompt, fontWeight = FontWeight.Bold, fontSize = 17.sp); Text("${p.category} • ${p.duration} • عمودي 9:16", color = Muted, fontSize = 12.sp) }
                            item { Text("سيناريو التعليق الصوتي", fontWeight = FontWeight.Bold); Surface(color = Panel, shape = RoundedCornerShape(12.dp)) { Text(p.script, Modifier.padding(14.dp), color = Color.White, fontSize = 14.sp) } }
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        val language = tts.setLanguage(Locale("ar"))
                                        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
                                            voiceStatus = "الصوت العربي غير مثبت. ثبّت بيانات تحويل النص إلى كلام العربية من إعدادات الهاتف."
                                        } else {
                                            tts.speak(p.script, TextToSpeech.QUEUE_FLUSH, null, "bouda_script_${p.id}")
                                            voiceStatus = "جارٍ قراءة السيناريو بصوت الجهاز"
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) { Text("▶ معاينة التعليق الصوتي") }
                                    OutlinedButton(onClick = {
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, "سيناريو AI Video Bouda")
                                            putExtra(Intent.EXTRA_TEXT, p.script + "\n\nالمشاهد:\n" + p.scenes.joinToString("\n"))
                                        }
                                        context.startActivity(Intent.createChooser(share, "تصدير السيناريو"))
                                    }, modifier = Modifier.fillMaxWidth()) { Text("مشاركة / تصدير السيناريو") }
                                    Text(voiceStatus, color = Muted, fontSize = 12.sp)
                                }
                            }
                            item { Text("تقسيم المشاهد", fontWeight = FontWeight.Bold) }
                            items(p.scenes) { scene -> Surface(color = Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { Text(scene, Modifier.padding(14.dp), color = Color.White, fontSize = 13.sp) } }
                            item { OutlinedButton(onClick = { projects = projects.filterNot { it.id == p.id }; saveProjects(context, projects); selected = null; page = "library" }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Delete, null); Text("حذف المشروع") } }
                            item { Text("يمكنك معاينة التعليق الصوتي عبر محرك الهاتف ومشاركة السيناريو. إنشاء مشاهد فيديو AI وملف MP4 ما زال يحتاج ربط محرك توليد خارجي.", color = Muted, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}
