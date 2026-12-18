package app.ramznegary

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class EncryptedPayload(
    val ciphertext: String,
    val salt: String,
    val nonce: String
)

object MessageCrypto {
    private const val ITERATIONS = 210_000
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private val random = SecureRandom()

    fun encrypt(plainText: String, passphrase: String): EncryptedPayload {
        require(passphrase.length >= 16) { "عبارت اتاق باید حداقل ۱۶ نویسه باشد." }
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(GCM_TAG_BITS, nonce))
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return EncryptedPayload(encode(encrypted), encode(salt), encode(nonce))
    }

    fun decrypt(payload: EncryptedPayload, passphrase: String): String {
        require(passphrase.length >= 16) { "عبارت اتاق باید حداقل ۱۶ نویسه باشد." }
        val salt = decode(payload.salt)
        val nonce = decode(payload.nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(GCM_TAG_BITS, nonce))
        return cipher.doFinal(decode(payload.ciphertext)).toString(Charsets.UTF_8)
    }

    // RZ1 format matches the original web prototype.
    fun encryptToCode(plainText: String, roomKey: String): String {
        val rawKey = decode(roomKey.trim())
        require(rawKey.size == 32) { "کلید مشترک معتبر نیست." }
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return "RZ1.${encode(nonce)}.${encode(encrypted)}"
    }

    fun decryptFromCode(code: String, roomKey: String): String {
        val rawKey = decode(roomKey.trim())
        require(rawKey.size == 32) { "کلید مشترک معتبر نیست." }
        val parts = code.trim().split(".")
        require(parts.size == 3 && parts[0] == "RZ1") { "قالب کد رمز‌شده معتبر نیست." }
        val nonce = decode(parts[1])
        require(nonce.size == 12) { "کد رمز‌شده معتبر نیست." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        return cipher.doFinal(decode(parts[2])).toString(Charsets.UTF_8)
    }

    fun newRoomKey(): String = ByteArray(32).also(random::nextBytes).let(::encode)

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP or Base64.URL_SAFE)
}


object RoomKeyVault {
    private const val STORE = "ramznegary_secure"
    private const val ALIAS = "ramznegary_room_key_v1"

    private fun secretKey(): javax.crypto.SecretKey {
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(ALIAS, null) as? javax.crypto.SecretKey
        if (existing != null) return existing
        val generator = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun save(context: android.content.Context, value: String) {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val combined = cipher.iv + encrypted
            val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
            context.getSharedPreferences(STORE, android.content.Context.MODE_PRIVATE)
                .edit().putString("room_key", encoded).apply()
        } catch (_: Exception) {
            context.getSharedPreferences(STORE, android.content.Context.MODE_PRIVATE)
                .edit().remove("room_key").apply()
        }
    }

    fun load(context: android.content.Context): String {
        return try {
            val encoded = context.getSharedPreferences(STORE, android.content.Context.MODE_PRIVATE)
                .getString("room_key", null) ?: return ""
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= 12) return ""
            val iv = combined.copyOfRange(0, 12)
            val encrypted = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(encrypted).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }
}
