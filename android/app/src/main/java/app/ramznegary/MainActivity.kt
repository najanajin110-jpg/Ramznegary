package app.ramznegary

import android.os.Bundle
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
import kotlinx.coroutines.delay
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

private data class VisibleMessage(val text: String, val sender: String, val expiresAt: Long)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent { RamznegaryApp() }
    }
}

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
    var message by remember { mutableStateOf("") }
    var conversionInput by remember { mutableStateOf("") }
    var conversionOutput by remember { mutableStateOf("") }
    var conversionNotice by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(15) }
    var signedIn by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
    var activeRoom by remember { mutableStateOf(false) }
    var messages by remember { mutableStateOf(listOf<VisibleMessage>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var notice by remember { mutableStateOf("برای شروع، حساب کاربری بساز؛ سپس در برنامه کلید مشترک تولید و برای مخاطبت ارسال کن.") }
    var channel by remember { mutableStateOf<io.github.jan.supabase.realtime.RealtimeChannel?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            now = System.currentTimeMillis()
            messages = messages.filter { it.expiresAt > now }
        }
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = chatMode == "direct", onClick = { chatMode = "direct" }, label = { Text("دونفره") })
                        FilterChip(selected = chatMode == "group", onClick = { chatMode = "group" }, label = { Text("گروهی") })
                    }
                    Text(if (chatMode == "direct") "برای گفت‌وگوی دونفره، کلید را فقط با همان یک نفر به اشتراک بگذار." else "برای گفت‌وگوی گروهی، همین کلید را با اعضای گروه به اشتراک بگذار.", color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = roomKey, onValueChange = { roomKey = it },
                        label = { Text("کلید مشترک اتاق") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                roomKey = MessageCrypto.newRoomKey()
                                savedRoomKey = roomKey
                                RoomKeyVault.save(context, roomKey)
                                notice = "کلید امن ساخته و در همین دستگاه ذخیره شد. حالا آن را کپی یا اشتراک‌گذاری کن."
                            }
                        ) { Text("ساخت کلید") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = savedRoomKey.isNotBlank(),
                            onClick = {
                                roomKey = savedRoomKey
                                notice = "کلید ذخیره‌شده بازیابی شد."
                            }
                        ) { Text("بازیابی کلید") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = roomKey.isNotBlank(),
                            onClick = {
                                savedRoomKey = roomKey
                                RoomKeyVault.save(context, roomKey)
                                notice = "کلید روی این دستگاه ذخیره شد."
                            }
                        ) { Text("ذخیره کلید") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = roomKey.isNotBlank(),
                            onClick = {
                                clipboard.setText(AnnotatedString(roomKey))
                                notice = "کلید کپی شد؛ حالا آن را برای مخاطب موردنظر بفرست."
                            }
                        ) { Text("کپی کلید") }
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = roomKey.isNotBlank(),
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(
                                    Intent.EXTRA_TEXT,
                                    "نوع گفتگو: ${if (chatMode == "direct") "دونفره" else "گروهی"}\nکلید گفت‌وگوی رمزنگاری‌شده: $roomKey\nدر برنامه رمزنگاری، همین نوع گفتگو را انتخاب و کلید را وارد کن."
                                )
                            }
                            context.startActivity(Intent.createChooser(send, "ارسال کلید"))
                        }
                    ) { Text("اشتراک‌گذاری کلید") }
                    Button(
                            enabled = !busy && roomKey.length >= 16,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        channel?.let { supabase.realtime.removeChannel(it) }
                                        // Ensure the current authenticated session JWT is applied to private Realtime channels.
                                        supabase.realtime.setAuth()
                                        val newChannel = supabase.realtime.channel(roomTopic(roomKey, chatMode)) { isPrivate = true }
                                        channel = newChannel
                                        launch {
                                            newChannel.broadcastFlow<JsonObject>("manual_code").collect { payload ->
                                                runCatching {
                                                    val code = payload["code"]!!.toString().trim('"')
                                                    val sender = payload["sender"]?.toString()?.trim('"') ?: "مخاطب"
                                                    withContext(Dispatchers.Main) {
                                                        conversionInput = code
                                                        conversionNotice = "کد رمز‌شده از $sender دریافت شد؛ برای خواندن، «تبدیل کد به پیام» را بزن."
                                                    }
                                                }
                                            }
                                        }
                                        launch {
                                            newChannel.broadcastFlow<JsonObject>("message").collect { payload ->
                                                runCatching {
                                                    val cipher = EncryptedPayload(
                                                        payload["ciphertext"]!!.toString().trim('"'),
                                                        payload["salt"]!!.toString().trim('"'),
                                                        payload["nonce"]!!.toString().trim('"')
                                                    )
                                                    val plain = MessageCrypto.decrypt(cipher, roomKey)
                                                    val ttl = payload["ttl"]!!.toString().toInt()
                                                    val sender = payload["sender"]!!.toString().trim('"')
                                                    withContext(Dispatchers.Main) {
                                                        messages = messages + VisibleMessage(plain, sender, System.currentTimeMillis() + ttl * 1000L)
                                                    }
                                                }
                                            }
                                        }
                                        withTimeout(20_000) {
                                            // Open the Realtime WebSocket explicitly before joining the private room.
                                            supabase.realtime.connect()
                                            newChannel.subscribe(blockUntilSubscribed = true)
                                        }
                                        activeRoom = true
                                        notice = if (chatMode == "direct") "اتاق دونفره فعال شد؛ منتظر ورود نفر دوم هستی. کلید را فقط برای همان شخص بفرست." else "اتاق گروهی فعال شد؛ منتظر ورود اعضای دیگر هستی. کلید را برای اعضای گروه بفرست."
                                    } catch (e: Exception) {
                                        activeRoom = false
                                        channel?.let { runCatching { supabase.realtime.removeChannel(it) } }
                                        channel = null
                                        val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "خطای شبکه"
                                        notice = if (e is kotlinx.coroutines.TimeoutCancellationException) {
                                            "اتصال بیش از ۲۰ ثانیه طول کشید. اینترنت، وضعیت Realtime و مجوز کانال خصوصی Supabase را بررسی کن."
                                        } else "اتصال به اتاق ناموفق بود: $detail"
                                    } finally { busy = false }
                                }
                            }
                        ) { Text(if (busy) "اتصال..." else "اتصال") }

                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("تبدیل پیام به کد / تبدیل کد به پیام", style = MaterialTheme.typography.titleMedium, color = Color.White)
                            Text("برای ارسال، متن را بنویس و به کد تبدیل کن؛ سپس کد را برای مخاطب متصل بفرست. برای دریافت، کد دریافتی را در کادر بگذار و رمزگشایی کن.", color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(value = conversionInput, onValueChange = { conversionInput = it }, label = { Text("متن پیام یا کد رمز‌شده RZ1") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(modifier = Modifier.weight(1f), enabled = roomKey.isNotBlank() && conversionInput.isNotBlank(), onClick = {
                                    runCatching { MessageCrypto.encryptToCode(conversionInput, roomKey) }.onSuccess { conversionOutput = it; conversionNotice = "پیام به کد رمز‌شده تبدیل شد." }.onFailure { conversionNotice = it.message ?: "تبدیل پیام ناموفق بود." }
                                }) { Text("تبدیل پیام به کد") }
                                OutlinedButton(modifier = Modifier.weight(1f), enabled = roomKey.isNotBlank() && conversionInput.isNotBlank(), onClick = {
                                    runCatching { MessageCrypto.decryptFromCode(conversionInput.trim(), roomKey) }.onSuccess { conversionOutput = it; conversionNotice = "کد با موفقیت به پیام تبدیل شد." }.onFailure { conversionNotice = "رمزگشایی نشد؛ کد و کلید را بررسی کن." }
                                }) { Text("تبدیل کد به پیام") }
                            }
                            Text("خروجی", color = Color.White)
                            OutlinedTextField(value = conversionOutput, onValueChange = { conversionOutput = it }, modifier = Modifier.fillMaxWidth(), minLines = 3, readOnly = true)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(modifier = Modifier.weight(1f), enabled = conversionOutput.isNotBlank(), onClick = { clipboard.setText(AnnotatedString(conversionOutput)); conversionNotice = "خروجی کپی شد." }) { Text("کپی خروجی") }
                                Button(modifier = Modifier.weight(1f), enabled = activeRoom && conversionOutput.startsWith("RZ1."), onClick = {
                                    scope.launch {
                                        runCatching {
                                            val payload = JsonObject(mapOf("code" to JsonPrimitive(conversionOutput), "sender" to JsonPrimitive(username)))
                                            channel!!.broadcast(event = "manual_code", message = payload)
                                        }.onSuccess { conversionNotice = "کد رمز‌شده برای مخاطب متصل ارسال شد." }.onFailure { conversionNotice = "ارسال کد ناموفق بود: ${it.message ?: "خطای نامشخص"}" }
                                    }
                                }) { Text("ارسال کد به مخاطب") }
                            }
                            Text(conversionNotice, color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    if (activeRoom) {
                        Text("زمان حذف پیام: $seconds ثانیه", color = Color.White)
                        Slider(value = seconds.toFloat(), onValueChange = { seconds = it.toInt().coerceIn(1, 60) }, valueRange = 1f..60f, steps = 58)
                        OutlinedTextField(
                            value = message, onValueChange = { message = it },
                            label = { Text("پیام") }, modifier = Modifier.fillMaxWidth(), minLines = 2
                        )
                        Button(
                            enabled = message.isNotBlank() && channel != null,
                            onClick = {
                                scope.launch {
                                    try {
                                        val encrypted = MessageCrypto.encrypt(message, roomKey)
                                        val payload = JsonObject(mapOf(
                                            "ciphertext" to JsonPrimitive(encrypted.ciphertext),
                                            "salt" to JsonPrimitive(encrypted.salt),
                                            "nonce" to JsonPrimitive(encrypted.nonce),
                                            "sender" to JsonPrimitive(username),
                                            "ttl" to JsonPrimitive(seconds)
                                        ))
                                        channel!!.broadcast(event = "message", message = payload)
                                        messages = messages + VisibleMessage(message, username, System.currentTimeMillis() + seconds * 1000L)
                                        message = ""
                                        notice = "پیام رمزگذاری‌شده ارسال شد."
                                    } catch (e: Exception) {
                                        notice = "ارسال پیام ناموفق بود: ${e.message ?: "خطای نامشخص"}"
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("ارسال رمزگذاری‌شده") }
                    }

                    messages.forEach { item ->
                        val remaining = ((item.expiresAt - now + 999) / 1000).coerceAtLeast(0)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(item.text, color = Color.White)
                                Text("${item.sender} • حذف در $remaining ثانیه", color = Color(0xFFB8C6E8))
                            }
                        }
                    }
                    TextButton(onClick = {
                        scope.launch {
                            runCatching { channel?.let { supabase.realtime.removeChannel(it) } }
                            channel = null
                            activeRoom = false
                            messages = emptyList()
                            roomKey = ""
                            supabase.auth.signOut()
                            signedIn = false
                            notice = "از حساب خارج شدی."
                        }
                    }) { Text("خروج از حساب و اتاق") }
                }

                HorizontalDivider(color = Color(0xFF34415F))
                Text(notice, color = Color(0xFFB8C6E8))
                Text(
                    "پیام‌ها فقط به‌صورت Broadcast موقت ارسال می‌شوند و در جدول پیام ذخیره نمی‌شوند. حذف زمان‌دار از رابط برنامه است؛ گیرنده می‌تواند پیش از حذف، محتوا را ثبت کند. رمزنگاری و ارتباط هنوز نیازمند آزمون امنیتی مستقل‌اند.",
                    color = Color(0xFFFFC58A), style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
