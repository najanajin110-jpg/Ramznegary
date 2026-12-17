package app.ramznegary

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.security.SecureRandom

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android blocks ordinary screenshots and recent-app previews for this activity.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent { RamznegaryApp() }
    }
}

@Composable
private fun RamznegaryApp() {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var signedIn by remember { mutableStateOf(false) }
    var roomKey by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(15) }
    var visibleMessages by remember { mutableStateOf(listOf<Pair<String, Int>>()) }
    var notice by remember { mutableStateOf("نمونه اولیه اندروید؛ ورود و ارسال گروهی هنوز به سرویس امن متصل نشده است.") }

    LaunchedEffect(visibleMessages) {
        while (visibleMessages.isNotEmpty()) {
            delay(1000)
            visibleMessages = visibleMessages.mapNotNull { (text, left) ->
                if (left <= 1) null else text to (left - 1)
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF91A9FF), background = Color(0xFF0B1020),
        surface = Color(0xFF141C30), onSurface = Color(0xFFEAF0FF)
    )) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("رمزنگاری خصوصی", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                if (!signedIn) {
                    Text("ورود به حساب کاربری", color = Color.White)
                    OutlinedTextField(username, { username = it }, label = { Text("نام کاربری") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(password, { password = it }, label = { Text("رمز اختصاصی") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Button(onClick = {
                        notice = if (username.isBlank() || password.length < 10) "نام کاربری را وارد کن و برای نمونه رمز حداقل ۱۰ کاراکتری بگذار." else "ورود نمایشی انجام شد؛ احراز هویت واقعی هنوز پیاده‌سازی نشده است."
                        if (username.isNotBlank() && password.length >= 10) signedIn = true
                    }, modifier = Modifier.fillMaxWidth()) { Text("ورود") }
                    Text("این صفحه فعلاً رابط نمایشی است؛ رمز عبور در این نسخه به حساب واقعی متصل نیست.", color = Color.LightGray)
                } else {
                    Text("اتاق گفتگو", color = Color.White)
                    OutlinedTextField(roomKey, { roomKey = it }, label = { Text("کلید / شناسه اتاق") }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = {
                        val bytes = ByteArray(32); SecureRandom().nextBytes(bytes)
                        roomKey = bytes.joinToString("") { "%02x".format(it) }
                        notice = "کلید تصادفی نمونه ساخته شد؛ برای استفاده واقعی باید امن با اعضا به اشتراک گذاشته شود."
                    }) { Text("ساخت کلید تصادفی نشست") }
                    Text("زمان محوشدن پیام‌ها: $seconds ثانیه", color = Color.White)
                    Slider(value = seconds.toFloat(), onValueChange = { seconds = it.toInt().coerceIn(1, 60) }, valueRange = 1f..60f, steps = 58)
                    OutlinedTextField(message, { message = it }, label = { Text("پیام") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(onClick = {
                        if (message.isNotBlank()) {
                            visibleMessages = visibleMessages + (message to seconds)
                            message = ""
                            notice = "پیام فقط در همین نمونه روی همین دستگاه نمایش داده می‌شود؛ ارسال شبکه‌ای هنوز متصل نیست."
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("نمایش پیام موقت (نمونه)") }
                    visibleMessages.forEach { (text, left) ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(text, color = Color.White)
                                Text("محو شدن در $left ثانیه", color = Color(0xFFB8C6E8))
                            }
                        }
                    }
                    TextButton(onClick = { signedIn = false; password = ""; visibleMessages = emptyList() }) { Text("خروج") }
                }
                Text(notice, color = Color(0xFFB8C6E8))
            }
        }
    }
}
