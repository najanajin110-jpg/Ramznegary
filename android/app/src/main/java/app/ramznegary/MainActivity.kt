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
import kotlinx.coroutines.delay

private data class TimedCipherMessage(
    val payload: EncryptedPayload,
    val expiresAt: Long
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent { RamznegaryApp() }
    }
}

@Composable
private fun RamznegaryApp() {
    var username by remember { mutableStateOf("") }
    var roomKey by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(15) }
    var messages by remember { mutableStateOf(listOf<TimedCipherMessage>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var notice by remember { mutableStateOf("رمزنگاری محلی AES-GCM فعال است؛ ارتباط شبکه‌ای و حساب کاربری هنوز راه‌اندازی نشده‌اند.") }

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
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("رمزنگاری خصوصی", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                Text("نسخه آزمایشی رمزنگاری‌شده", color = Color(0xFFB8C6E8))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("نام نمایشی") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = roomKey,
                    onValueChange = { roomKey = it },
                    label = { Text("عبارت محرمانه اتاق (حداقل ۱۲ نویسه)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedButton(onClick = {
                    roomKey = MessageCrypto.newRoomKey()
                    notice = "کلید تصادفی جدید ساخته شد. آن را فقط از مسیر امن به اعضای مورد اعتماد بده."
                }) { Text("ساخت کلید تصادفی ۲۵۶ بیتی") }

                Text("زمان حذف پیام: $seconds ثانیه", color = Color.White)
                Slider(
                    value = seconds.toFloat(),
                    onValueChange = { seconds = it.toInt().coerceIn(1, 60) },
                    valueRange = 1f..60f,
                    steps = 58
                )
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    label = { Text("پیام") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
                Button(
                    onClick = {
                        if (username.isBlank()) {
                            notice = "ابتدا نام نمایشی را وارد کن."
                        } else if (roomKey.length < 12) {
                            notice = "عبارت اتاق باید حداقل ۱۲ نویسه باشد."
                        } else if (message.isNotBlank()) {
                            try {
                                val encrypted = MessageCrypto.encrypt(message, roomKey)
                                messages = messages + TimedCipherMessage(
                                    encrypted,
                                    System.currentTimeMillis() + seconds * 1000L
                                )
                                message = ""
                                notice = "پیام پیش از نمایش با AES-GCM رمز شد و فقط در همین دستگاه بازگشایی می‌شود."
                            } catch (e: Exception) {
                                notice = "رمزنگاری انجام نشد: ${e.message ?: "خطای نامشخص"}"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("رمزنگاری و نمایش موقت") }

                messages.forEach { item ->
                    val remaining = ((item.expiresAt - now + 999) / 1000).coerceAtLeast(0)
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val decoded = remember(item, roomKey) {
                                runCatching { MessageCrypto.decrypt(item.payload, roomKey) }
                            }
                            Text(
                                decoded.getOrElse { "بازگشایی ممکن نیست؛ عبارت اتاق اشتباه است یا پیام دستکاری شده." },
                                color = Color.White
                            )
                            Text("فرستنده: $username • حذف در $remaining ثانیه", color = Color(0xFFB8C6E8))
                        }
                    }
                }
                TextButton(onClick = {
                    messages = emptyList()
                    message = ""
                    notice = "پیام‌های موقت از حافظه نمایشی برنامه پاک شدند."
                }) { Text("پاک‌کردن همه پیام‌ها") }
                HorizontalDivider(color = Color(0xFF34415F))
                Text(notice, color = Color(0xFFB8C6E8))
                Text(
                    "محدودیت مهم: این نسخه هنوز ورود واقعی، ارسال بین دستگاه‌ها، اتاق گروهی یا پاک‌سازی تضمینی ندارد. برای پیام خصوصی واقعی استفاده نکن.",
                    color = Color(0xFFFFC58A),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
