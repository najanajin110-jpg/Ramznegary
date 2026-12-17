package app.ramznegary

import android.os.Bundle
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

private fun roomTopic(key: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
    val hex = bytes.joinToString("") { "%02x".format(it) }
    return "room:$hex"
}

@Composable
private fun RamznegaryApp() {
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var roomKey by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(15) }
    var signedIn by remember { mutableStateOf(false) }
    var creatingAccount by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var activeRoom by remember { mutableStateOf(false) }
    var messages by remember { mutableStateOf(listOf<VisibleMessage>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var notice by remember { mutableStateOf("برای شروع، حساب کاربری بساز یا وارد شو.") }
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !creatingAccount, onClick = { creatingAccount = false }, label = { Text("ورود") })
                        FilterChip(selected = creatingAccount, onClick = { creatingAccount = true }, label = { Text("ساخت حساب") })
                    }
                    OutlinedTextField(
                        value = username, onValueChange = { username = it.trim().lowercase() },
                        label = { Text("نام کاربری (۳ تا ۲۴ نویسه انگلیسی)") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    OutlinedTextField(
                        value = password, onValueChange = { password = it },
                        label = { Text("رمز عبور (حداقل ۱۲ نویسه)") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    Button(
                        enabled = !busy && username.isNotBlank() && password.length >= 12,
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    if (creatingAccount) {
                                        notice = registerUsername(username, password)
                                    }
                                    supabase.auth.signInWith(Email) {
                                        email = accountEmail(username)
                                        this.password = password
                                    }
                                    signedIn = true
                                    password = ""
                                    notice = "ورود موفق بود. برای گفت‌وگو یک کلید اتاق وارد یا تولید کن."
                                } catch (e: Exception) {
                                    notice = e.message ?: "ورود یا ساخت حساب انجام نشد."
                                } finally { busy = false }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (busy) "در حال انجام..." else if (creatingAccount) "ساخت حساب و ورود" else "ورود") }
                } else {
                    OutlinedTextField(
                        value = roomKey, onValueChange = { roomKey = it },
                        label = { Text("کلید مشترک اتاق") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            roomKey = MessageCrypto.newRoomKey()
                            notice = "کلید ۲۵۶ بیتی ساخته شد؛ آن را فقط به اعضای موردنظر بده."
                        }) { Text("ساخت کلید اتاق") }
                        Button(
                            enabled = !busy && roomKey.length >= 12,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        channel?.let { supabase.realtime.removeChannel(it) }
                                        val newChannel = supabase.realtime.channel(roomTopic(roomKey)) { isPrivate = true }
                                        channel = newChannel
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
                                        newChannel.subscribe(blockUntilSubscribed = true)
                                        activeRoom = true
                                        notice = "به اتاق متصل شدی. هرکسی حساب داشته باشد و کلید اتاق را بداند می‌تواند عضو شود."
                                    } catch (e: Exception) {
                                        notice = "اتصال به اتاق ناموفق بود: ${e.message ?: "خطای شبکه"}"
                                    } finally { busy = false }
                                }
                            }
                        ) { Text(if (busy) "اتصال..." else "ورود به اتاق") }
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

private data class EncryptedPayload(
    val ciphertext: String,
    val salt: String,
    val nonce: String
)

private object MessageCrypto {
    private const val ITERATIONS = 210_000
    private const val KEY_BITS = 256
    private val secureRandom = java.security.SecureRandom()

    fun newRoomKey(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return android.util.Base64.encodeToString(
            bytes,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
    }

    private fun deriveKey(roomKey: String, salt: ByteArray): javax.crypto.SecretKey {
        require(roomKey.length >= 12) { "کلید اتاق کوتاه است." }
        val spec = javax.crypto.spec.PBEKeySpec(roomKey.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            val raw = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            javax.crypto.spec.SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun encrypt(plainText: String, roomKey: String): EncryptedPayload {
        val salt = ByteArray(16).also(secureRandom::nextBytes)
        val nonce = ByteArray(12).also(secureRandom::nextBytes)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            deriveKey(roomKey, salt),
            javax.crypto.spec.GCMParameterSpec(128, nonce)
        )
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val flags = android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        return EncryptedPayload(
            android.util.Base64.encodeToString(encrypted, flags),
            android.util.Base64.encodeToString(salt, flags),
            android.util.Base64.encodeToString(nonce, flags)
        )
    }

    fun decrypt(payload: EncryptedPayload, roomKey: String): String {
        val flags = android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        val salt = android.util.Base64.decode(payload.salt, flags)
        val nonce = android.util.Base64.decode(payload.nonce, flags)
        val ciphertext = android.util.Base64.decode(payload.ciphertext, flags)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            deriveKey(roomKey, salt),
            javax.crypto.spec.GCMParameterSpec(128, nonce)
        )
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }
}
