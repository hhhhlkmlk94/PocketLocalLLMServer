package com.localapi.llmserver.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.model.LocalModelScanner
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class PersistedSettings(
    val engineKind: EngineKind = EngineKind.LLAMA_CPP,
    val selectedModelPath: String = "",
    val port: Int = 8765,
    val apiKey: String = "",
    val contextSize: Int = 8192,
    val scanFolders: List<String> = emptyList()
)

class ServerPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): PersistedSettings {
        val key = ensureApiKey()
        val storedFolders = prefs.getStringSet(KEY_SCAN_FOLDERS, null)
        val folders = if (storedFolders.isNullOrEmpty()) {
            LocalModelScanner.defaultScanFolders()
        } else {
            storedFolders.toList().sorted()
        }

        return PersistedSettings(
            engineKind = EngineKind.fromId(prefs.getString(KEY_ENGINE, EngineKind.LLAMA_CPP.id)),
            selectedModelPath = prefs.getString(KEY_MODEL_PATH, "") ?: "",
            port = prefs.getInt(KEY_PORT, 8765).coerceIn(1024, 65535),
            apiKey = key,
            contextSize = prefs.getInt(KEY_CTX, 8192).coerceIn(256, 262144),
            scanFolders = folders
        )
    }

    fun save(settings: PersistedSettings) {
        val cleanKey = settings.apiKey.trim()
        require(cleanKey.length >= 8) { "API Key 长度不能少于 8 个字符" }
        saveEncryptedApiKey(cleanKey)

        prefs.edit()
            .putString(KEY_ENGINE, settings.engineKind.id)
            .putString(KEY_MODEL_PATH, settings.selectedModelPath)
            .putInt(KEY_PORT, settings.port.coerceIn(1024, 65535))
            .putInt(KEY_CTX, settings.contextSize.coerceIn(256, 262144))
            .putStringSet(KEY_SCAN_FOLDERS, settings.scanFolders.toSet())
            .apply()
    }

    fun regenerateApiKey(): String {
        val generated = generateRandomApiKey()
        saveEncryptedApiKey(generated)
        return generated
    }

    fun writeRuntimeApiKeyFile(apiKey: String): File {
        val dir = File(appContext.filesDir, "engine")
        dir.mkdirs()
        val keyFile = File(dir, "api_key.txt")
        keyFile.writeText(apiKey.trim())
        keyFile.setReadable(false, false)
        keyFile.setReadable(true, true)
        keyFile.setWritable(false, false)
        keyFile.setWritable(true, true)
        return keyFile
    }

    private fun ensureApiKey(): String {
        val encrypted = prefs.getString(KEY_API_KEY_ENC, null)
        if (!encrypted.isNullOrBlank()) {
            val decrypted = decryptFromKeystore(encrypted)
            if (!decrypted.isNullOrBlank() && decrypted.length >= 8) {
                return decrypted
            }
        }
        val fresh = generateRandomApiKey()
        saveEncryptedApiKey(fresh)
        return fresh
    }

    private fun saveEncryptedApiKey(rawKey: String) {
        val blob = encryptWithKeystore(rawKey)
        prefs.edit().putString(KEY_API_KEY_ENC, blob).apply()
    }

    private fun encryptWithKeystore(plaintext: String): String {
        val key = getOrCreateSecretKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    private fun decryptFromKeystore(encoded: String): String? {
        return runCatching {
            val parts = encoded.split(':', limit = 2)
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val key = getOrCreateSecretKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "pocket_llm_server_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "pocket_llm_api_key_v1"

        private const val KEY_API_KEY_ENC = "api_key_enc"
        private const val KEY_ENGINE = "engine_kind"
        private const val KEY_MODEL_PATH = "selected_model_path"
        private const val KEY_PORT = "port"
        private const val KEY_CTX = "context_size"
        private const val KEY_SCAN_FOLDERS = "scan_folders"

        fun generateRandomApiKey(): String {
            val bytes = ByteArray(18)
            SecureRandom().nextBytes(bytes)
            val hex = bytes.joinToString("") { "%02x".format(it) }
            return "sk-local-$hex"
        }
    }
}
