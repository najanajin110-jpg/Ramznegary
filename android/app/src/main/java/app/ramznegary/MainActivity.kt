package app.ramznegary

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

private const val SUPABASE_URL = "https://ohbgfeacwpszzgjeertv.supabase.co"
private const val SUPABASE_KEY = "sb_publishable_mN0Aii05bLwWPDMPZZOp-g_SdIbAqsd"
private val supabase = createSupabaseClient(SUPABASE_URL, SUPABASE_KEY) {
    install(Auth)
    install(Postgrest)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent { RamznegaryApp() }
    }
}

private data class ChatMessage(
    val id: String,
    val senderId: String,
    val sender: String,
    val text: String,
    val status: String
)

private fun roomId(key: String, mode: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest("$mode:$key".toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

private fun jsonText(row: JsonObject, name: String): String =
    row[name]?.jsonPrimitive?.contentOrNull.orEmpty()

@Composable
private fun RamznegaryApp() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var savedRoomKey by remember { mutableStateOf(RoomKeyVault.load(context)) }
    var roomKey by remember { mutableStateOf(savedRoomKey) }
    var chatMode by remember { mutableStateOf("direct") }
    var messageDraft by remember { mutableStateOf("") }
    var messageFilter by remember { mutableStateOf("all") }
    val chatMessages = remember { mutableStateListOf<ChatMessage>() }
    var chatNotice by remember { mutableStateOf("پس از اتصال، پیام معمولی بنویس و ارسال کن.") }
    var notice by remember { mutableStateOf("برای شروع، کلید مشترک را وارد کن یا یک کلید تازه بساز.") }
    var authReady by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var activeRoom by remember { mutableStateOf(false) }
    var activeRoomId by remember { mutableStateOf<String?>(null) }
    var currentUserId by remember { mutableStateOf<String?>(null) }
    val visibleMessages = chatMessages.filter { message ->
        when (messageFilter) {
            "sent" -> message.senderId == currentUserId
            "received" -> message.senderId != currentUserId
            else -> true
        }
    }
    var pollJob by remember { mutableStateOf<Job?>(null) }

    suspend fun refreshMessages(room: String, userId: String, key: String) {
        val rows = supabase.from("chat_messages").select {
            filter { eq("room_id", room) }
        }.decodeList<JsonObject>()

        val refreshed = rows.sortedBy { jsonText(it, "created_at") }.mapNotNull { row ->
            val id = jsonText(row, "id")
            val senderId = jsonText(row, "sender_id")
            val encrypted = jsonText(row, "ciphertext")
            if (id.isBlank() || senderId.isBlank() || encrypted.isBlank()) return@mapNotNull null
            val plain = runCatching { MessageCrypto.decryptFromCode(encrypted, key) }.getOrNull()
                ?: return@mapNotNull null

            if (senderId != userId) {
                val receipt = supabase.from("chat_message_receipts").select {
                    filter {
                        eq("message_id", id)
                        eq("user_id", userId)
                    }
                }.decodeList<JsonObject>()
                if (receipt.isEmpty()) {
                    supabase.from("chat_message_receipts").insert(
                        JsonObject(mapOf(
                            "message_id" to JsonPrimitive(id),
                            "user_id" to JsonPrimitive(userId)
                        ))
                    )
                }
            }

            val status = if (senderId == userId) {
                val receipts = supabase.from("chat_message_receipts").select {
                    filter { eq("message_id", id) }
                }.decodeList<JsonObject>()
                if (receipts.any { jsonText(it, "user_id") != userId }) "دریافت‌شده ✓✓" else "ارسال‌شده ✓"
            } else {
                "دریافت شد"
            }
            ChatMessage(
                id = id,
                senderId = senderId,
                sender = if (senderId == userId) "من" else "طرف مقابل",
                text = plain,
                status = status
            )
        }
        chatMessages.clear()
        chatMessages.addAll(refreshed)
    }

    LaunchedEffect(Unit) {
        try {
            if (supabase.auth.currentSessionOrNull() == null) {
                supabase.auth.signInAnonymously()
            }
            currentUserId = supabase.auth.currentUserOrNull()?.id
                ?: throw IllegalStateException("شناسه کاربر ناشناس دریافت نشد.")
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
                    "پیام‌ها با کلید مشترک رمزنگاری و در صندوق گفت‌وگو ذخیره می‌شوند.",
                    color = Color(0xFFB8C6E8)
                )

                if (!authReady) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(authError ?: "در حال آماده‌سازی اتصال امن...", color = Color(0xFFB8C6E8))
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().weight(0.38f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                    Text("نوع گفتگو", color = Color.White)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = chatMode == "direct",
                            onClick = {
                                pollJob?.cancel()
                                activeRoom = false
                                activeRoomId = null
                                chatMode = "direct"
                            },
                            label = { Text("دونفره") }
                        )
                        FilterChip(
                            selected = chatMode == "group",
                            onClick = {
                                pollJob?.cancel()
                                activeRoom = false
                                activeRoomId = null
                                chatMode = "group"
                            },
                            label = { Text("گروهی") }
                        )
                    }

                    OutlinedTextField(
                        value = roomKey,
                        onValueChange = {
                            roomKey = it
                            pollJob?.cancel()
                            activeRoom = false
                            activeRoomId = null
                        },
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
                                pollJob?.cancel()
                                activeRoom = false
                                activeRoomId = null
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
                                activeRoomId = null
                                pollJob?.cancel()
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
                                pollJob?.cancel()
                                activeRoom = false
                                try {
                                    val uid = currentUserId ?: error("ورود کاربر کامل نشده است.")
                                    val keyForRoom = roomKey.trim()
                                    val rid = roomId(keyForRoom, chatMode)

                                    val membership = supabase.from("chat_room_members").select {
                                        filter {
                                            eq("room_id", rid)
                                            eq("user_id", uid)
                                        }
                                    }.decodeList<JsonObject>()

                                    if (membership.isEmpty()) {
                                        supabase.from("chat_room_members").insert(
                                            JsonObject(mapOf(
                                                "room_id" to JsonPrimitive(rid),
                                                "user_id" to JsonPrimitive(uid)
                                            ))
                                        )
                                    }

                                    refreshMessages(rid, uid, keyForRoom)
                                    activeRoomId = rid
                                    activeRoom = true
                                    notice = "به صندوق گفت‌وگو وصل شدی. پیام‌های قبلی هم بارگذاری شدند."
                                    pollJob = scope.launch {
                                        while (activeRoom && activeRoomId == rid) {
                                            try {
                                                refreshMessages(rid, uid, keyForRoom)
                                                chatNotice = "صندوق پیام همگام است."
                                            } catch (e: Exception) {
                                                chatNotice = "همگام‌سازی ناموفق؛ اتصال اینترنت را بررسی کن."
                                            }
                                            delay(2200)
                                        }
                                    }
                                } catch (e: Exception) {
                                    notice = e.message ?: "اتصال به صندوق پیام ناموفق بود."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    ) {
                        Text(if (busy) "در حال اتصال..." else if (activeRoom) "متصل هستی" else "اتصال به گفتگو")
                    }

                    }

                    Card(
                        modifier = Modifier.fillMaxWidth().weight(0.62f),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF141C30))
                    ) {
                        Column(
                            Modifier.fillMaxSize().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("صندوق گفتگو", style = MaterialTheme.typography.titleLarge, color = Color.White)
                                Text(if (activeRoom) "همگام" else "قطع", color = if (activeRoom) Color(0xFF8FE0B0) else Color(0xFFFFC58A))
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = messageFilter == "all",
                                    onClick = { messageFilter = "all" },
                                    label = { Text("همه (${chatMessages.size})") }
                                )
                                FilterChip(
                                    selected = messageFilter == "sent",
                                    onClick = { messageFilter = "sent" },
                                    label = { Text("ارسالی (${chatMessages.count { it.senderId == currentUserId }})") }
                                )
                                FilterChip(
                                    selected = messageFilter == "received",
                                    onClick = { messageFilter = "received" },
                                    label = { Text("دریافتی (${chatMessages.count { it.senderId != currentUserId }})") }
                                )
                            }
                            LazyColumn(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (visibleMessages.isEmpty()) {
                                    item {
                                        Text(
                                            when (messageFilter) {
                                                "sent" -> "هنوز پیامی ارسال نکرده‌ای."
                                                "received" -> "هنوز پیامی دریافت نکرده‌ای."
                                                else -> if (activeRoom) "هنوز پیامی در این گفتگو نیست. اولین پیام را بفرست." else "برای دیدن پیام‌ها ابتدا به گفتگو وصل شو."
                                            },
                                            color = Color(0xFFB8C6E8),
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp)
                                        )
                                    }
                                }
                                items(visibleMessages, key = { it.id }) { message ->
                                    Surface(
                                        color = if (message.sender == "من") Color(0xFF203F88) else Color(0xFF25324E),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(10.dp)) {
                                            Text(message.sender, style = MaterialTheme.typography.labelSmall, color = Color(0xFFB8C6E8))
                                            Text(message.text, color = Color.White)
                                            Text(message.status, style = MaterialTheme.typography.labelSmall, color = Color(0xFFB8C6E8))
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = messageDraft,
                                    onValueChange = { messageDraft = it },
                                    modifier = Modifier.weight(1f).heightIn(min = 56.dp, max = 112.dp),
                                    label = { Text("پیام بنویس...") },
                                    enabled = activeRoom,
                                    minLines = 1,
                                    maxLines = 3
                                )
                                Button(
                                    modifier = Modifier.height(56.dp),
                                    enabled = activeRoom && messageDraft.isNotBlank() && !busy,
                                    onClick = {
                                        val plain = messageDraft.trim()
                                        val rid = activeRoomId
                                        val uid = currentUserId
                                        val key = roomKey.trim()
                                        if (rid != null && uid != null) {
                                            scope.launch {
                                                busy = true
                                                try {
                                                    val encrypted = MessageCrypto.encryptToCode(plain, key)
                                                    val messageId = UUID.randomUUID().toString()
                                                    val createdAt = Instant.now().toString()
                                                    supabase.from("chat_messages").insert(
                                                        JsonObject(mapOf(
                                                            "id" to JsonPrimitive(messageId),
                                                            "room_id" to JsonPrimitive(rid),
                                                            "sender_id" to JsonPrimitive(uid),
                                                            "ciphertext" to JsonPrimitive(encrypted),
                                                            "created_at" to JsonPrimitive(createdAt)
                                                        ))
                                                    )
                                                    chatMessages.add(
                                                        ChatMessage(messageId, uid, "من", plain, "ارسال‌شده ✓")
                                                    )
                                                    messageDraft = ""
                                                    chatNotice = "پیام در صندوق امن ذخیره شد؛ منتظر دریافت مخاطب است."
                                                } catch (e: Exception) {
                                                    chatNotice = "ارسال ناموفق بود: ${e.message ?: "خطای نامشخص"}"
                                                } finally {
                                                    busy = false
                                                }
                                            }
                                        }
                                    }
                                ) { Text(if (busy) "..." else "ارسال") }
                            }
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
                    "متن پیام فقط روی دستگاه رمزگشایی می‌شود؛ سرور متن رمز‌شده را نگه می‌دارد. دریافت‌شدن زمانی ثبت می‌شود که دستگاه مقصد پیام را همگام کند.",
                    color = Color(0xFFFFC58A),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
