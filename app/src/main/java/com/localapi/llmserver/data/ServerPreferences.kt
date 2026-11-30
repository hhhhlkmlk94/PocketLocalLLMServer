package com.localapi.llmserver.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.localapi.llmserver.engine.BmoeDenseMode
import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.engine.FlashAttnMode
import com.localapi.llmserver.engine.KvCacheType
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
    val modelAlias: String = "",
    val port: Int = 8765,
    val apiKey: String = "",
    val selectedDevice: String = "auto",
    val nGpuLayers: Int = 99,
    val contextSize: Int = 8192,
    val threads: Int = 6,
    val kvCacheType: KvCacheType = KvCacheType.Q8_0,
    val flashAttn: FlashAttnMode = FlashAttnMode.AUTO,
    val bmoeAutoPlan: Boolean = true,
    val bmoeDenseMode: BmoeDenseMode = BmoeDenseMode.AUTO,
    val bmoeCacheMb: Int = 0,
    val bmoePrefillDevice: String = "auto",
    val customArgsRaw: String = "",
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
            modelAlias = prefs.getString(KEY_MODEL_ALIAS, "") ?: "",
            port = prefs.getInt(KEY_PORT, 8765).coerceIn(1024, 65535),
            apiKey = key,
            selectedDevice = prefs.getString(KEY_DEVICE, "auto") ?: "auto",
            nGpuLayers = prefs.getInt(KEY_NGL, 99).coerceIn(0, 999),
            contextSize = prefs.getInt(KEY_CTX, 8192).coerceIn(256, 262144),
            threads = prefs.getInt(KEY_THREADS, 6).coerceIn(1, 16),
            kvCacheType = KvCacheType.fromCli(prefs.getString(KEY_KV_TYPE, KvCacheType.Q8_0.cliValue)),
            flashAttn = FlashAttnMode.fromCli(prefs.getString(KEY_FLASH_ATTN, FlashAttnMode.AUTO.cliValue)),
            bmoeAutoPlan = prefs.getBoolean(KEY_BMOE_AUTO_PLAN, true),
            bmoeDenseMode = BmoeDenseMode.fromCli(prefs.getString(KEY_BMOE_DENSE, BmoeDenseMode.AUTO.cliValue)),
            bmoeCacheMb = prefs.getInt(KEY_BMOE_CACHE_MB, 0).coerceAtLeast(0),
            bmoePrefillDevice = prefs.getString(KEY_BMOE_PREFILL, "auto") ?: "auto",
            customArgsRaw = prefs.getString(KEY_CUSTOM_ARGS, "") ?: "",
            scanFolders = folders
        )
    }

    fun save(settings: PersistedSettings) {
        val cleanKey = settings.apiKey.trim()
        require(cleanKey.length >= 8) { "API key must be at least 8 characters" }
        saveEncryptedApiKey(cleanKey)

        prefs.edit()
            .putString(KEY_ENGINE, settings.engineKind.id)
            .putString(KEY_MODEL_PATH, settings.selectedModelPath)
            .putString(KEY_MODEL_ALIAS, settings.modelAlias)
            .putInt(KEY_PORT, settings.port.coerceIn(1024, 65535))
            .putString(KEY_DEVICE, settings.selectedDevice)
            .putInt(KEY_NGL, settings.nGpuLayers.coerceIn(0, 999))
            .putInt(KEY_CTX, settings.contextSize.coerceIn(256, 262144))
            .putInt(KEY_THREADS, settings.threads.coerceIn(1, 16))
            .putString(KEY_KV_TYPE, settings.kvCacheType.cliValue)
            .putString(KEY_FLASH_ATTN, settings.flashAttn.cliValue)
            .putBoolean(KEY_BMOE_AUTO_PLAN, settings.bmoeAutoPlan)
            .putString(KEY_BMOE_DENSE, settings.bmoeDenseMode.cliValue)
            .putInt(KEY_BMOE_CACHE_MB, settings.bmoeCacheMb.coerceAtLeast(0))
            .putString(KEY_BMOE_PREFILL, settings.bmoePrefillDevice)
            .putString(KEY_CUSTOM_ARGS, settings.customArgsRaw)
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
        private const val KEY_MODEL_ALIAS = "model_alias"
        private const val KEY_PORT = "port"
        private const val KEY_DEVICE = "selected_device"
        private const val KEY_NGL = "n_gpu_layers"
        private const val KEY_CTX = "context_size"
        private const val KEY_THREADS = "threads"
        private const val KEY_KV_TYPE = "kv_cache_type"
        private const val KEY_FLASH_ATTN = "flash_attn"
        private const val KEY_BMOE_AUTO_PLAN = "bmoe_auto_plan"
        private const val KEY_BMOE_DENSE = "bmoe_dense_mode"
        private const val KEY_BMOE_CACHE_MB = "bmoe_cache_mb"
        private const val KEY_BMOE_PREFILL = "bmoe_prefill_device"
        private const val KEY_CUSTOM_ARGS = "custom_args"
        private const val KEY_SCAN_FOLDERS = "scan_folders"

        fun generateRandomApiKey(): String {
            val bytes = ByteArray(18)
            SecureRandom().nextBytes(bytes)
            val hex = bytes.joinToString("") { "%02x".format(it) }
            return "sk-local-$hex"
        }
    }
}
