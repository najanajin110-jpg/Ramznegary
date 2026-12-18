package app.ramznegary

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.media.MediaScannerConnection
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MEDIA_SUPABASE_URL = "https://ohbgfeacwpszzgjeertv.supabase.co"
private const val MEDIA_SUPABASE_KEY = "sb_publishable_mN0Aii05bLwWPDMPZZOp-g_SdIbAqsd"
private const val MEDIA_BUCKET = "encrypted-media"
private const val MEDIA_CHUNK_BYTES = 16 * 1024 * 1024
private const val MAX_MEDIA_FILE_BYTES = 1024L * 1024L * 1024L
private const val SIGNED_URL_SECONDS = 7 * 24 * 60 * 60

object MediaTransfer {
    suspend fun upload(
        context: Context,
        uris: List<Uri>,
        accessToken: String,
        userId: String,
        onProgress: (String) -> Unit = {}
    ): String = withContext(Dispatchers.IO) {
        require(uris.isNotEmpty()) { "ابتدا حداقل یک عکس یا ویدئو انتخاب کن." }
        val bundleId = java.util.UUID.randomUUID().toString()
        val uploadedPaths = mutableListOf<String>()
        val files = JSONArray()
        try {
            uris.forEachIndexed { fileIndex, uri ->
                val meta = queryMeta(context, uri)
                require(meta.size in 1..MAX_MEDIA_FILE_BYTES) {
                    "حجم فایل «${meta.name}» باید بیشتر از صفر و حداکثر ۱ گیگابایت باشد."
                }
                val fileKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val fileJson = JSONObject()
                    .put("name", meta.name)
                    .put("mime", meta.mime)
                    .put("key", b64(fileKey))
                val chunks = JSONArray()
                context.contentResolver.openInputStream(uri)?.use { input ->
                    var chunkIndex = 0
                    var processed = 0L
                    while (true) {
                        val plain = readChunk(input, MEDIA_CHUNK_BYTES)
                        if (plain.isEmpty()) break
                        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(fileKey, "AES"), GCMParameterSpec(128, nonce))
                        cipher.updateAAD("RZM1:$fileIndex:$chunkIndex".toByteArray(Charsets.UTF_8))
                        val encrypted = cipher.doFinal(plain)
                        val objectBytes = nonce + encrypted
                        val path = "$userId/$bundleId/$fileIndex/$chunkIndex.bin"
                        uploadObject(path, objectBytes, accessToken)
                        uploadedPaths += path
                        val signedUrl = createSignedUrl(path, accessToken)
                        chunks.put(JSONObject().put("url", signedUrl).put("plainBytes", plain.size))
                        processed += plain.size
                        chunkIndex++
                        onProgress("آپلود ${fileIndex + 1}/${uris.size}: ${meta.name} — ${(processed * 100 / meta.size).coerceAtMost(100)}٪")
                    }
                } ?: throw IllegalStateException("خواندن فایل «${meta.name}» ممکن نشد.")
                fileJson.put("chunks", chunks)
                files.put(fileJson)
            }
            val payload = JSONObject().put("v", 1).put("files", files).toString()
            "RZM1." + b64(payload.toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            uploadedPaths.asReversed().forEach { path -> runCatching { deleteObject(path, accessToken) } }
            throw e
        }
    }

    suspend fun downloadAndDecrypt(context: Context, code: String): String = withContext(Dispatchers.IO) {
        val clean = code.trim()
        require(clean.startsWith("RZM1.")) { "کد رسانه معتبر نیست؛ باید با RZM1 شروع شود." }
        val json = JSONObject(String(unb64(clean.removePrefix("RZM1.")), Charsets.UTF_8))
        require(json.optInt("v") == 1) { "نسخه کد رسانه پشتیبانی نمی‌شود." }
        val files = json.getJSONArray("files")
        require(files.length() in 1..100) { "تعداد فایل‌های کد معتبر نیست." }
        val outputDir = File(context.cacheDir, "ramznegary-media").apply { mkdirs() }
        val savedNames = mutableListOf<String>()
        for (i in 0 until files.length()) {
            val item = files.getJSONObject(i)
            val name = safeFileName(item.optString("name", "media-$i.bin"))
            val mime = item.optString("mime", "application/octet-stream")
            val key = unb64(item.getString("key"))
            require(key.size == 32) { "کلید فایل معتبر نیست." }
            val temp = File.createTempFile("rzmedia-", ".tmp", outputDir)
            try {
                temp.outputStream().buffered().use { output ->
                    val chunks = item.getJSONArray("chunks")
                    require(chunks.length() in 1..256) { "تعداد بخش‌های فایل معتبر نیست." }
                    for (j in 0 until chunks.length()) {
                        val chunk = chunks.getJSONObject(j)
                        val encrypted = downloadObject(chunk.getString("url"))
                        require(encrypted.size > 28) { "بخش رمز‌شده ناقص است." }
                        val nonce = encrypted.copyOfRange(0, 12)
                        val ciphertext = encrypted.copyOfRange(12, encrypted.size)
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                        cipher.updateAAD("RZM1:$i:$j".toByteArray(Charsets.UTF_8))
                        output.write(cipher.doFinal(ciphertext))
                    }
                }
                saveToDownloads(context, temp, name, mime)
                savedNames += name
            } finally {
                temp.delete()
            }
        }
        "رمزگشایی و ذخیره ${savedNames.size} فایل انجام شد:\n" + savedNames.joinToString("\n") +
            "\n\nمحل ذخیره: پوشه Download/Ramznegary"
    }

    private data class FileMeta(val name: String, val mime: String, val size: Long)

    private fun queryMeta(context: Context, uri: Uri): FileMeta {
        var name = "media-${System.currentTimeMillis()}"
        var size = -1L
        val cursor: Cursor? = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = it.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0) name = it.getString(nameIndex) ?: name
                if (sizeIndex >= 0 && !it.isNull(sizeIndex)) size = it.getLong(sizeIndex)
            }
        }
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        return FileMeta(safeFileName(name), mime, size)
    }

    private fun readChunk(input: java.io.InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024 * 1024)
        while (out.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count < 0) break
            if (count == 0) continue
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun uploadObject(path: String, bytes: ByteArray, token: String) {
        val encodedPath = path.split("/").joinToString("/") { enc(it) }
        val connection = (URL("$MEDIA_SUPABASE_URL/storage/v1/object/$MEDIA_BUCKET/$encodedPath").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 30000
            readTimeout = 120000
            doOutput = true
            setRequestProperty("apikey", MEDIA_SUPABASE_KEY)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/octet-stream")
            setRequestProperty("x-upsert", "false")
        }
        try {
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (body.contains("ENCRYPTED_MEDIA_QUOTA_EXCEEDED")) {
                    throw IllegalStateException("سقف رایگان ۱ گیگابایتی فضای رسانه پر شده است.")
                }
                throw IllegalStateException("آپلود ناموفق بود ($code): ${body.take(250)}")
            }
        } finally { connection.disconnect() }
    }

    private fun createSignedUrl(path: String, token: String): String {
        val encodedPath = path.split("/").joinToString("/") { enc(it) }
        val connection = (URL("$MEDIA_SUPABASE_URL/storage/v1/object/sign/$MEDIA_BUCKET/$encodedPath").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("apikey", MEDIA_SUPABASE_KEY)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use {
                it.write(JSONObject().put("expiresIn", SIGNED_URL_SECONDS).toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                .bufferedReader().use { it.readText() }
            if (code !in 200..299) throw IllegalStateException("ساخت لینک دریافت ناموفق بود ($code).")
            val signed = JSONObject(body).optString("signedURL")
            require(signed.isNotBlank()) { "لینک دریافت ساخته نشد." }
            return when {
                signed.startsWith("http") -> signed
                signed.startsWith("/storage/v1/") -> "$MEDIA_SUPABASE_URL$signed"
                signed.startsWith("/object/") -> "$MEDIA_SUPABASE_URL/storage/v1$signed"
                else -> "$MEDIA_SUPABASE_URL/storage/v1/$signed"
            }
        } finally { connection.disconnect() }
    }

    private fun downloadObject(url: String): ByteArray {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 30000
            readTimeout = 120000
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("دریافت بخش رسانه ناموفق بود ($code).")
            return connection.inputStream.use { it.readBytes() }
        } finally { connection.disconnect() }
    }

    private fun deleteObject(path: String, token: String) {
        val encodedPath = path.split("/").joinToString("/") { enc(it) }
        val connection = (URL("$MEDIA_SUPABASE_URL/storage/v1/object/$MEDIA_BUCKET/$encodedPath").openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("apikey", MEDIA_SUPABASE_KEY)
            setRequestProperty("Authorization", "Bearer $token")
        }
        try { connection.responseCode } finally { connection.disconnect() }
    }

    private fun saveToDownloads(context: Context, source: File, name: String, mime: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Ramznegary")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("ساخت فایل خروجی در پوشه دانلود ممکن نشد.")
            try {
                context.contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
                    ?: throw IllegalStateException("ذخیره فایل خروجی ممکن نشد.")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw e
            }
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Ramznegary").apply { mkdirs() }
            source.copyTo(File(dir, name), overwrite = true)
        }
    }

    private fun safeFileName(value: String): String =
        value.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._-]"), "_").take(100).ifBlank { "media.bin" }

    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun unb64(value: String): ByteArray = Base64.decode(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}
