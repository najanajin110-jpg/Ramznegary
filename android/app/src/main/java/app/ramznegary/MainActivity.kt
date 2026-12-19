package app.ramznegary

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

private data class ChatMessage(val id: Long, val sender: String, val text: String)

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
    var roomKey by remember { mutableStateOf(savedRoomKey) }
    var chatMode by remember { mutableStateOf("direct") }
    var messageDraft by remember { mutableStateOf("") }
    val chatMessages = remember { mutableStateListOf<ChatMessage>() }
    var chatNotice by remember { mutableStateOf("پس از اتصال، پیام معمولی بنویس و ارسال کن.") }
    var notice by remember { mutableStateOf("برای شروع، کلید مشترک را وارد کن یا یک کلید تازه بساز.") }
    var authReady by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var activeRoom by remember { mutableStateOf(false) }
    var channel by remember { mutableStateOf<io.github.jan.supabase.realtime.RealtimeChannel?>(null) }
    var receiveJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        try {
            if (supabase.auth.currentSessionOrNull() == null) {
                supabase.auth.signInAnonymously()
            }
            authReady = true
            authError = null
        } catch (e: Exception) {
            authError = e.message ?: "ورود خودکار امن انجام نشد."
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
                Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("رمزنگاری", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                Text(
                    "فقط با کلید مشترک وصل شو؛ پیام‌ها خودکار رمزنگاری و ردوبدل می‌شوند.",
                    color = Color(0xFFB8C6E8)
                )

                if (!authReady) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(authError ?: "در حال آماده‌سازی اتصال امن...", color = Color(0xFFB8C6E8))
                } else {
                    Text("نوع گفتگو", color = Color.White)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = chatMode == "direct",
                            onClick = { chatMode = "direct"; activeRoom = false },
                            label = { Text("دونفره") }
                        )
                        FilterChip(
                            selected = chatMode == "group",
                            onClick = { chatMode = "group"; activeRoom = false },
                            label = { Text("گروهی") }
                        )
                    }

                    OutlinedTextField(
                        value = roomKey,
                        onValueChange = { roomKey = it; activeRoom = false },
                        label = { Text("کلید مشترک") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                roomKey = MessageCrypto.newRoomKey()
                                savedRoomKey = roomKey
                                RoomKeyVault.save(context, roomKey)
                                activeRoom = false
                                notice = "کلید تازه ساخته و روی همین دستگاه ذخیره شد؛ آن را فقط با اعضای موردنظر به اشتراک بگذار."
                            }
                        ) { Text("ساخت کلید") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = roomKey.isNotBlank(),
                            onClick = {
                                clipboard.setText(AnnotatedString(roomKey.trim()))
                                notice = "کلید کپی شد."
                            }
                        ) { Text("کپی کلید") }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = savedRoomKey.isNotBlank(),
                            onClick = {
                                roomKey = savedRoomKey
                                activeRoom = false
                                notice = "کلید ذخیره‌شده بازیابی شد."
                            }
                        ) { Text("بازیابی کلید") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = roomKey.isNotBlank(),
                            onClick = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, "کلید مشترک گفت‌وگو: ${roomKey.trim()}\nنوع گفتگو: ${if (chatMode == "direct") "دونفره" else "گروهی"}")
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "اشتراک کلید"))
                            }
                        ) { Text("اشتراک کلید") }
                    }

                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && roomKey.trim().length >= 20,
                        onClick = {
                            scope.launch {
                                busy = true
                                activeRoom = false
                                receiveJob?.cancel()
                                try {
                                    channel?.let { runCatching { supabase.realtime.removeChannel(it) } }
                                    val keyForRoom = roomKey.trim()
                                    supabase.realtime.setAuth()
                                    val newChannel = supabase.realtime.channel(roomTopic(keyForRoom, chatMode)) {
                                        isPrivate = true
                                        broadcast {
                                            acknowledgeBroadcasts = true
                                        }
                                    }
                                    channel = newChannel
                                    receiveJob = scope.launch {
                                        newChannel.broadcastFlow<JsonObject>("manual_code").collect { payload ->
                                            runCatching {
                                                val code = payload["code"]?.toString()?.trim('"') ?: return@runCatching
                                                val plain = MessageCrypto.decryptFromCode(code, keyForRoom)
                                                chatMessages.add(ChatMessage(System.nanoTime(), "طرف مقابل", plain))
                                            }.onFailure {
                                                chatNotice = "یک پیام نامعتبر یا با کلید متفاوت دریافت شد."
                                            }
                                        }
                                    }
                                    withTimeout(20_000) {
                                        supabase.realtime.connect()
                                        newChannel.subscribe(blockUntilSubscribed = true)
                                    }
                                    chatMessages.clear()
                                    activeRoom = true
                                    notice = "متصل شدی. حالا پیام معمولی بفرست."
                                } catch (e: Exception) {
                                    receiveJob?.cancel()
                                    receiveJob = null
                                    channel?.let { runCatching { supabase.realtime.removeChannel(it) } }
                                    channel = null
                                    notice = e.message ?: "اتصال برقرار نشد. اینترنت و کلید را بررسی کن."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    ) {
                        Text(if (busy) "در حال اتصال..." else if (activeRoom) "متصل هستی" else "اتصال به گفتگو")
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF141C30))
                    ) {
                        Column(
                            Modifier.fillMaxSize().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("گفتگو", style = MaterialTheme.typography.titleLarge, color = Color.White)
                                Text(if (activeRoom) "آنلاین" else "قطع", color = if (activeRoom) Color(0xFF8FE0B0) else Color(0xFFFFC58A))
                            }
                            LazyColumn(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(chatMessages, key = { it.id }) { message ->
                                    Surface(
                                        color = if (message.sender == "من") Color(0xFF203F88) else Color(0xFF25324E),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(10.dp)) {
                                            Text(message.sender, style = MaterialTheme.typography.labelSmall, color = Color(0xFFB8C6E8))
                                            Text(message.text, color = Color.White)
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = messageDraft,
                                onValueChange = { messageDraft = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("پیام بنویس...") },
                                enabled = activeRoom,
                                minLines = 1,
                                maxLines = 4
                            )
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = activeRoom && messageDraft.isNotBlank() && !busy,
                                onClick = {
                                    val plain = messageDraft.trim()
                                    val activeChannel = channel
                                    val activeKey = roomKey.trim()
                                    if (activeChannel != null) {
                                        scope.launch {
                                            busy = true
                                            try {
                                                val encrypted = MessageCrypto.encryptToCode(plain, activeKey)
                                                val payload = JsonObject(
                                                    mapOf("code" to JsonPrimitive(encrypted))
                                                )
                                                activeChannel.broadcast("manual_code", payload)
                                                chatMessages.add(ChatMessage(System.nanoTime(), "من", plain))
                                                messageDraft = ""
                                                chatNotice = "پیام ارسال شد."
                                            } catch (e: Exception) {
                                                chatNotice = e.message ?: "ارسال پیام ناموفق بود."
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    }
                                }
                            ) { Text(if (busy) "در حال ارسال..." else "ارسال") }
                            Text(chatNotice, color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                Text(notice, color = Color(0xFFB8C6E8), style = MaterialTheme.typography.bodySmall)
                if (authError != null) {
                    Text(
                        "ورود خودکار بدون حساب کاربری انجام نشد. ورود ناشناس (Anonymous Sign-ins) باید در تنظیمات Auth پروژه Supabase فعال باشد. جزئیات: $authError",
                        color = Color(0xFFFFC58A),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    "پیام متنی با AES-GCM و کلید مشترک رمزنگاری می‌شود. این نسخه تاریخچه دائمی ندارد؛ پیام‌ها فقط هنگام آنلاین بودن اعضا از طریق اتصال زنده ردوبدل می‌شوند.",
                    color = Color(0xFFFFC58A),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
