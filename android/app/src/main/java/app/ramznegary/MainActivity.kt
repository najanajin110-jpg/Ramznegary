package app.ramznegary

import android.os.Bundle
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val SUPABASE_URL = "https://ohbgfeacwpszzgjeertv.supabase.co"
private const val SUPABASE_KEY = "sb_publishable_mN0Aii05bLwWPDMPZZOp-g_SdIbAqsd"
private val supabase = createSupabaseClient(SUPABASE_URL, SUPABASE_KEY) {
    install(Auth)
    install(Realtime)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent { RamznegaryApp() }
    }
}

private data class ChatMessage(val sender: String, val text: String, val time: Long)

private fun accountEmail(username: String) = username.trim().lowercase() + "@accounts.ramznegary.app"

private suspend fun registerUsername(username: String, password: String): String = withContext(Dispatchers.IO) {
    val connection = (URL("$SUPABASE_URL/functions/v1/register-username").openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 15000
        readTimeout = 15000
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("apikey", SUPABASE_KEY)
    }
    try {
        val body = JSONObject().put("username", username).put("password", password).toString()
        connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val response = stream.bufferedReader().use { it.readText() }
        val parsed = JSONObject(response)
        if (code !in 200..299) throw IllegalStateException(parsed.optString("error", "ساخت حساب ناموفق بود."))
        "حساب ساخته شد."
    } finally {
        connection.disconnect()
    }
}

private fun roomTopic(key: String, mode: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest("$mode:$key".toByteArray(Charsets.UTF_8))
    val hex = bytes.joinToString("") { "%02x".format(it) }
    return "room:$hex"
}

@Composable
private fun RamznegaryApp() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var savedRoomKey by remember { mutableStateOf(RoomKeyVault.load(context)) }
    var chatMode by remember { mutableStateOf("direct") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var roomKey by remember { mutableStateOf("") }
    var messageDraft by remember { mutableStateOf("") }
    val chatMessages = remember { mutableStateListOf<ChatMessage>() }
    var chatNotice by remember { mutableStateOf("پس از اتصال، پیام‌ها را همین‌جا بنویس و بفرست.") }
    var signedIn by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
    var activeRoom by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("برای شروع، حساب کاربری بساز؛ سپس در برنامه کلید مشترک تولید و برای مخاطبت ارسال کن.") }
    var channel by remember { mutableStateOf<io.github.jan.supabase.realtime.RealtimeChannel?>(null) }
    var selectedMediaUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var mediaCodeInput by remember { mutableStateOf("") }
    var mediaCodeOutput by remember { mutableStateOf("") }
    var mediaNotice by remember { mutableStateOf("می‌توانی چند عکس و ویدئو را هم‌زمان انتخاب کنی.") }
    var mediaBusy by remember { mutableStateOf(false) }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        selectedMediaUris = uris
        mediaNotice = if (uris.isEmpty()) "فایلی انتخاب نشد." else "${uris.size} فایل برای ارسال انتخاب شد."
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF91A9FF),
        background = Color(0xFF0B1020),
        surface = Color(0xFF141C30),
        onSurface = Color(0xFFEAF0FF)
    )) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("رمزنگاری خصوصی", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                Text(if (signedIn) "حساب: $username" else "حساب کاربری مستقل", color = Color(0xFFB8C6E8))

                if (!signedIn) {
                    Text("برای ورود به برنامه، حساب بساز یا با همان مشخصات قبلی وارد شو.", color = Color(0xFFB8C6E8))
                    OutlinedTextField(
                        value = username, onValueChange = { username = it.trim().lowercase() },
                        label = { Text("نام کاربری (۳ تا ۲۴ نویسه انگلیسی)") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    OutlinedTextField(
                        value = password, onValueChange = { password = it },
                        label = { Text("رمز عبور (حداقل ۱۶ نویسه)") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    Text(
                        "اگر نام کاربری جدید باشد حساب ساخته می‌شود؛ اگر قبلاً حساب ساخته‌ای، با همان نام کاربری و رمز وارد می‌شوی.",
                        color = Color(0xFFFFD18A), style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        enabled = !busy && username.isNotBlank() && password.length >= 16,
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    runCatching { registerUsername(username, password) }
                                    supabase.auth.signInWith(Email) {
                                        email = accountEmail(username)
                                        this.password = password
                                    }
                                    signedIn = true
                                    password = ""
                                    notice = "ورود موفق بود. حالا می‌توانی کلید مشترک بسازی و برای مخاطبت بفرستی."
                                } catch (e: Exception) {
                                    notice = e.message ?: "ساخت حساب یا ورود انجام نشد."
                                } finally { busy = false }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (busy) "در حال ورود..." else "ساخت حساب / ورود") }
                } else {
                    Text("نوع گفتگو", color = Color.White)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = chatMode == "direct", onClick = { chatMode = "direct"; activeRoom = false }, label = { Text("دونفره") })
                        FilterChip(selected = chatMode == "group", onClick = { chatMode = "group"; activeRoom = false }, label = { Text("چندنفره / گروهی") })
                    }
                    Text(
                        if (chatMode == "direct") "این حالت را فقط با یک نفر استفاده کنید؛ هر دو باید دقیقاً یک کلید داشته باشید."
                        else "این حالت را برای گروه انتخاب کنید؛ همه اعضا باید دقیقاً یک کلید مشترک وارد کنند.",
                        color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            roomKey = MessageCrypto.newRoomKey()
                            savedRoomKey = roomKey
                            RoomKeyVault.save(context, roomKey)
                            activeRoom = false
                            notice = "کلید مشترک ساخته شد و روی دستگاه ذخیره شد. آن را برای مخاطب یا اعضای گروه بفرست."
                        }
                    ) { Text("تولید کلید مشترک") }
                    OutlinedTextField(
                        value = roomKey, onValueChange = { roomKey = it; activeRoom = false },
                        label = { Text("کلید مشترک را اینجا وارد کنید") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && roomKey.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                activeRoom = false
                                try {
                                    channel?.let { supabase.realtime.removeChannel(it) }
                                    supabase.realtime.setAuth()
                                    val keyForRoom = roomKey.trim()
                                    val newChannel = supabase.realtime.channel(roomTopic(keyForRoom, chatMode)) { isPrivate = true }
                                    channel = newChannel
                                    launch {
                                        newChannel.broadcastFlow<JsonObject>("manual_code").collect { payload ->
                                            runCatching {
                                                val code = payload["code"]!!.toString().trim('"')
                                                val sender = payload["sender"]?.toString()?.trim('"') ?: "مخاطب"
                                                withContext(Dispatchers.Main) {
                                                    if (roomKey.trim() == keyForRoom) {
                                                        val plain = MessageCrypto.decryptFromCode(code, keyForRoom)
                                                        chatMessages.add(ChatMessage(sender, plain, System.currentTimeMillis()))
                                                        chatNotice = "پیام رمزگشایی شد و دریافت شد."
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    withTimeout(20_000) {
                                        supabase.realtime.connect()
                                        newChannel.subscribe(blockUntilSubscribed = true)
                                    }
                                    activeRoom = true
                                    chatMessages.clear()
                                    notice = if (chatMode == "direct") "به گفت‌وگوی دونفره متصل شدی. پیام‌ها خودکار رمزنگاری و ارسال می‌شوند." else "به گفت‌وگوی گروهی متصل شدی. اعضا با همین کلید و همین حالت متصل شوند."
                                } catch (e: Exception) {
                                    channel?.let { runCatching { supabase.realtime.removeChannel(it) } }
                                    channel = null
                                    val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "خطای شبکه"
                                    notice = if (e is kotlinx.coroutines.TimeoutCancellationException) {
                                        "اتصال در ۲۰ ثانیه برقرار نشد. کلید و اینترنت را بررسی کن؛ می‌توانی همچنان کد را کپی کنی و دستی بفرستی."
                                    } else "اتصال برقرار نشد: $detail"
                                } finally { busy = false }
                            }
                        }
                    ) { Text(if (busy) "در حال اتصال..." else if (activeRoom) "متصل شدی" else "اتصال") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f), enabled = roomKey.isNotBlank(),
                            onClick = {
                                clipboard.setText(AnnotatedString(roomKey.trim()))
                                notice = "کلید مشترک کپی شد؛ آن را برای مخاطب بفرست."
                            }
                        ) { Text("کپی کلید") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f), enabled = savedRoomKey.isNotBlank(),
                            onClick = {
                                roomKey = savedRoomKey
                                activeRoom = false
                                notice = "کلید ذخیره‌شده بازیابی شد."
                            }
                        ) { Text("بازیابی کلید") }
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(), enabled = roomKey.isNotBlank(),
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, "نوع گفتگو: ${if (chatMode == "direct") "دونفره" else "گروهی"}\nکلید مشترک: ${roomKey.trim()}\nدر برنامه همین نوع گفتگو را انتخاب و کلید را وارد کن.")
                            }
                            context.startActivity(Intent.createChooser(send, "ارسال کلید مشترک"))
                        }
                    ) { Text("اشتراک‌گذاری کلید") }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(), enabled = roomKey.isNotBlank(),
                        onClick = {
                            savedRoomKey = roomKey.trim()
                            RoomKeyVault.save(context, savedRoomKey)
                            notice = "کلید مشترک روی این دستگاه ذخیره شد."
                        }
                    ) { Text("ذخیره کلید") }

                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("گفت‌وگوی رمزنگاری‌شده", style = MaterialTheme.typography.titleMedium, color = Color.White)
                            Text(if (activeRoom) "اتصال برقرار است؛ متن پیام فقط پس از رمزگشایی روی دستگاه گیرنده نمایش داده می‌شود." else "برای شروع گفتگو ابتدا کلید مشترک را وارد و اتصال را بزن.", color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                            if (chatMessages.isEmpty()) Text("هنوز پیامی در این نشست دریافت یا ارسال نشده است.", color = Color(0xFF9EACCE))
                            chatMessages.takeLast(60).forEach { item ->
                                Surface(color = if (item.sender == username) Color(0xFF203F88) else Color(0xFF25324E), shape = MaterialTheme.shapes.large) {
                                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                        Text(item.sender, color = Color(0xFFB8C6E8), style = MaterialTheme.typography.labelSmall)
                                        Text(item.text, color = Color.White)
                                    }
                                }
                            }
                            OutlinedTextField(value = messageDraft, onValueChange = { messageDraft = it }, label = { Text("پیام خود را بنویس...") }, modifier = Modifier.fillMaxWidth(), minLines = 2, enabled = activeRoom)
                            Button(modifier = Modifier.fillMaxWidth(), enabled = activeRoom && messageDraft.isNotBlank() && !busy, onClick = {
                                val plain = messageDraft.trim()
                                val activeChannel = channel
                                val activeKey = roomKey.trim()
                                if (activeChannel == null) { chatNotice = "ابتدا به اتاق وصل شو." }
                                else {
                                    scope.launch {
                                        busy = true
                                        try {
                                            val encryptedCode = MessageCrypto.encryptToCode(plain, activeKey)
                                            val payload = JsonObject(mapOf("code" to JsonPrimitive(encryptedCode), "sender" to JsonPrimitive(username)))
                                            activeChannel.broadcast("manual_code", payload)
                                            chatMessages.add(ChatMessage(username, plain, System.currentTimeMillis()))
                                            messageDraft = ""
                                            chatNotice = "پیام رمزنگاری و ارسال شد."
                                        } catch (e: Exception) {
                                            chatNotice = e.message ?: "ارسال پیام انجام نشد."
                                        } finally { busy = false }
                                    }
                                }
                            }) { Text(if (busy) "در حال ارسال..." else "ارسال پیام") }
                            Text(chatNotice, color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("ارسال چند عکس و ویدئو به‌صورت رمز‌شده", style = MaterialTheme.typography.titleMedium, color = Color.White)
                            Text(
                                "چند فایل را با هم انتخاب کن. هر فایل روی گوشی و قبل از آپلود رمزگذاری می‌شود و به قطعه‌های کوچک تقسیم می‌شود. کد خروجی را برای مخاطب بفرست؛ برای بازکردن کد، نیازی به واردکردن دوباره کلید اتاق نیست.",
                                color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !mediaBusy,
                                onClick = { mediaPicker.launch(arrayOf("image/*", "video/*")) }
                            ) { Text("انتخاب چند عکس و ویدئو") }
                            Text(
                                if (selectedMediaUris.isEmpty()) "فایلی انتخاب نشده است." else "تعداد فایل‌های انتخاب‌شده: ${selectedMediaUris.size}",
                                color = Color.White
                            )
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !mediaBusy && selectedMediaUris.isNotEmpty(),
                                onClick = {
                                    scope.launch {
                                        mediaBusy = true
                                        mediaNotice = "در حال رمزگذاری و آپلود فایل‌ها..."
                                        try {
                                            val accessToken = supabase.auth.currentSessionOrNull()?.accessToken
                                                ?: throw IllegalStateException("نشست ورود منقضی شده است؛ دوباره وارد حساب شو.")
                                            val tokenParts = accessToken.split(".")
                                            require(tokenParts.size == 3) { "نشست ورود معتبر نیست." }
                                            val claims = JSONObject(String(Base64.decode(tokenParts[1], Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8))
                                            val userId = claims.getString("sub")
                                            mediaCodeOutput = MediaTransfer.upload(context, selectedMediaUris, accessToken, userId)
                                            mediaNotice = "همه فایل‌ها رمزگذاری و آپلود شدند. کد را کپی و برای مخاطب بفرست."
                                        } catch (e: Exception) {
                                            mediaNotice = e.message ?: "ارسال فایل‌ها ناموفق بود."
                                        } finally { mediaBusy = false }
                                    }
                                }
                            ) { Text(if (mediaBusy) "در حال پردازش..." else "رمزگذاری و آپلود همه فایل‌ها") }
                            OutlinedTextField(
                                value = mediaCodeOutput,
                                onValueChange = { mediaCodeOutput = it },
                                label = { Text("کد اشتراک‌گذاری فایل‌ها") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 3,
                                readOnly = true
                            )
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = mediaCodeOutput.isNotBlank(),
                                onClick = {
                                    clipboard.setText(AnnotatedString(mediaCodeOutput))
                                    mediaNotice = "کد رسانه کپی شد؛ آن را برای مخاطب بفرست."
                                }
                            ) { Text("کپی کد فایل‌ها") }
                            HorizontalDivider(color = Color(0xFF34415F))
                            Text("دریافت چند فایل", style = MaterialTheme.typography.titleSmall, color = Color.White)
                            OutlinedTextField(
                                value = mediaCodeInput,
                                onValueChange = { mediaCodeInput = it },
                                label = { Text("کد رسانه RZM1 را وارد کن") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 3
                            )
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !mediaBusy && mediaCodeInput.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        mediaBusy = true
                                        mediaNotice = "در حال دریافت و رمزگشایی فایل‌ها..."
                                        try {
                                            mediaNotice = MediaTransfer.downloadAndDecrypt(context, mediaCodeInput)
                                        } catch (e: Exception) {
                                            mediaNotice = e.message ?: "دریافت یا رمزگشایی فایل‌ها ناموفق بود."
                                        } finally { mediaBusy = false }
                                    }
                                }
                            ) { Text("دریافت و رمزگشایی همه فایل‌ها") }
                            Text(mediaNotice, color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                            Text(
                                "سقف ذخیره‌سازی پروژه ۱ گیگابایت است؛ هر فایل حداکثر ۱ گیگابایت و هر قطعه کمتر از ۵۰ مگابایت است. لینک‌های دریافت پس از ۷ روز منقضی می‌شوند.",
                                color = Color(0xFFFFC58A), style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }

                    TextButton(onClick = {
                        scope.launch {
                            runCatching { channel?.let { supabase.realtime.removeChannel(it) } }
                            channel = null
                            activeRoom = false
                            roomKey = ""
                            supabase.auth.signOut()
                            signedIn = false
                            notice = "از حساب خارج شدی."
                        }
                    }) { Text("خروج از حساب و اتاق") }
                }

                HorizontalDivider(color = Color(0xFF34415F))
                Text(notice, color = Color(0xFFB8C6E8))
                Text("پیام‌های متنی با AES-GCM و کلید مشترک رمزنگاری می‌شوند و از طریق اتصال زنده ارسال می‌شوند. این نسخه هنوز تاریخچه دائمی پیام‌ها ندارد و ارتباط باید روی دو دستگاه واقعی آزمایش شود.", color = Color(0xFFFFC58A), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
