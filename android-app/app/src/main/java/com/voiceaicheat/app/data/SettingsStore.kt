package com.voiceaicheat.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.voiceaicheat.app.protocol.ProtocolCodec

data class AppSettings(
    val apiKey: String = "",
    val groqApiKey: String = "",
    val sttEngine: String = SettingsStore.STT_ENGINE_GROQ_V3,
    val masterSystemPrompt: String = SettingsStore.DEFAULT_MASTER_SYSTEM_PROMPT,
    val primaryModel: String = "gemini-4-hydrogen",
    val fallbackModel: String = "gemini-3.5-flash-lite",
    val sttModel: String = "gemini-3.5-flash-lite",
    val thinkingLevel: String = "LOW", // LOW / MEDIUM / HIGH
    val queryMode: Int = ProtocolCodec.QUERY_MODE_TURBO,
    val micSensitivity: Int = ProtocolCodec.MIC_SENS_WHISPER,
    val audioCodec: Int = ProtocolCodec.AUDIO_CODEC_RAW_PCM_16,
    val audioTxMode: Int = ProtocolCodec.AUDIO_TX_AFTER_STOP,
    val scrollLines: Int = 2,
    val wordWrapMode: Int = ProtocolCodec.WORD_WRAP_BY_WORD,
    val activeSubjectId: Int = 1,
    val activeSubpromptId: Int = ProtocolCodec.ID_NONE,
    val chatCacheLimitKb: Int = ProtocolCodec.CACHE_LIMIT_DEFAULT_KB
)

/**
 * Local-only encrypted storage for Gemini API key and app preferences.
 * Keys never leave the device and are never logged or committed to git.
 */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = createPrefs(context)

    private fun createPrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "voice_ai_secure_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            context.getSharedPreferences("voice_ai_prefs_fallback", Context.MODE_PRIVATE)
        }
    }

    fun load(): AppSettings {
        return AppSettings(
            apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
            groqApiKey = prefs.getString(KEY_GROQ_API_KEY, "") ?: "",
            sttEngine = prefs.getString(KEY_STT_ENGINE, STT_ENGINE_GROQ_V3) ?: STT_ENGINE_GROQ_V3,
            masterSystemPrompt = prefs.getString(KEY_MASTER_PROMPT, DEFAULT_MASTER_SYSTEM_PROMPT)
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_MASTER_SYSTEM_PROMPT,
            primaryModel = prefs.getString(KEY_PRIMARY_MODEL, "gemini-4-hydrogen") ?: "gemini-4-hydrogen",
            fallbackModel = prefs.getString(KEY_FALLBACK_MODEL, "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite",
            sttModel = prefs.getString(KEY_STT_MODEL, "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite",
            thinkingLevel = prefs.getString(KEY_THINKING_LEVEL, "LOW") ?: "LOW",
            queryMode = prefs.getInt(KEY_QUERY_MODE, ProtocolCodec.QUERY_MODE_TURBO),
            micSensitivity = prefs.getInt(KEY_MIC_SENS, ProtocolCodec.MIC_SENS_WHISPER),
            audioCodec = prefs.getInt(KEY_AUDIO_CODEC, ProtocolCodec.AUDIO_CODEC_RAW_PCM_16),
            audioTxMode = prefs.getInt(KEY_AUDIO_TX_MODE, ProtocolCodec.AUDIO_TX_AFTER_STOP),
            scrollLines = prefs.getInt(KEY_SCROLL_LINES, 2).coerceIn(1, 6),
            wordWrapMode = prefs.getInt(KEY_WORD_WRAP_MODE, ProtocolCodec.WORD_WRAP_BY_WORD).coerceIn(0, 1),
            activeSubjectId = prefs.getInt(KEY_ACTIVE_SUBJECT, 1),
            activeSubpromptId = prefs.getInt(KEY_ACTIVE_SUBPROMPT, ProtocolCodec.ID_NONE),
            chatCacheLimitKb = prefs.getInt(KEY_CACHE_LIMIT_KB, ProtocolCodec.CACHE_LIMIT_DEFAULT_KB)
                .coerceIn(ProtocolCodec.CACHE_LIMIT_MIN_KB, ProtocolCodec.CACHE_LIMIT_MAX_KB)
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_API_KEY, settings.apiKey.trim())
            .putString(KEY_GROQ_API_KEY, settings.groqApiKey.trim())
            .putString(KEY_STT_ENGINE, settings.sttEngine)
            .putString(KEY_MASTER_PROMPT, settings.masterSystemPrompt.trim().ifEmpty { DEFAULT_MASTER_SYSTEM_PROMPT })
            .putString(KEY_PRIMARY_MODEL, settings.primaryModel.trim().ifEmpty { "gemini-4-hydrogen" })
            .putString(KEY_FALLBACK_MODEL, settings.fallbackModel.trim().ifEmpty { "gemini-3.5-flash-lite" })
            .putString(KEY_STT_MODEL, settings.sttModel.trim().ifEmpty { "gemini-3.5-flash-lite" })
            .putString(KEY_THINKING_LEVEL, settings.thinkingLevel.uppercase())
            .putInt(KEY_QUERY_MODE, settings.queryMode)
            .putInt(KEY_MIC_SENS, settings.micSensitivity)
            .putInt(KEY_AUDIO_CODEC, settings.audioCodec)
            .putInt(KEY_AUDIO_TX_MODE, settings.audioTxMode)
            .putInt(KEY_SCROLL_LINES, settings.scrollLines.coerceIn(1, 6))
            .putInt(KEY_WORD_WRAP_MODE, settings.wordWrapMode.coerceIn(0, 1))
            .putInt(KEY_ACTIVE_SUBJECT, settings.activeSubjectId)
            .putInt(KEY_ACTIVE_SUBPROMPT, settings.activeSubpromptId)
            .putInt(
                KEY_CACHE_LIMIT_KB,
                settings.chatCacheLimitKb.coerceIn(ProtocolCodec.CACHE_LIMIT_MIN_KB, ProtocolCodec.CACHE_LIMIT_MAX_KB)
            )
            .apply()
    }

    fun loadUiLayout(): ProtocolCodec.UiLayoutConfig {
        val hex = prefs.getString(KEY_UI_LAYOUT_HEX, null) ?: return ProtocolCodec.UiLayoutConfig()
        if (hex.length != 42 && hex.length != 40 && hex.length != 32) return ProtocolCodec.UiLayoutConfig()
        return try {
            val byteCount = hex.length / 2
            val bytes = ByteArray(byteCount) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            ProtocolCodec.decodeUiLayout(bytes) ?: ProtocolCodec.UiLayoutConfig()
        } catch (_: Exception) {
            ProtocolCodec.UiLayoutConfig()
        }
    }

    fun saveUiLayout(cfg: ProtocolCodec.UiLayoutConfig) {
        val bytes = ProtocolCodec.encodeUiLayout(cfg)
        val hex = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        prefs.edit().putString(KEY_UI_LAYOUT_HEX, hex).apply()
    }

    fun loadKeyboardConfig(): ProtocolCodec.KeyboardConfig {
        val b64 = prefs.getString(KEY_KEYBOARD_CFG_B64, null) ?: return ProtocolCodec.KeyboardConfig()
        return try {
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            ProtocolCodec.decodeKeyboardConfig(bytes) ?: ProtocolCodec.KeyboardConfig()
        } catch (_: Exception) {
            ProtocolCodec.KeyboardConfig()
        }
    }

    fun saveKeyboardConfig(cfg: ProtocolCodec.KeyboardConfig) {
        val bytes = ProtocolCodec.encodeKeyboardConfig(cfg)
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        prefs.edit().putString(KEY_KEYBOARD_CFG_B64, b64).apply()
    }

    companion object {
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_GROQ_API_KEY = "groq_api_key"
        private const val KEY_STT_ENGINE = "stt_engine"
        private const val KEY_MASTER_PROMPT = "master_system_prompt"
        private const val KEY_PRIMARY_MODEL = "primary_model"
        private const val KEY_FALLBACK_MODEL = "fallback_model"
        private const val KEY_STT_MODEL = "stt_model"
        private const val KEY_THINKING_LEVEL = "thinking_level"
        private const val KEY_QUERY_MODE = "query_mode"
        private const val KEY_MIC_SENS = "mic_sensitivity"
        private const val KEY_AUDIO_CODEC = "audio_codec"
        private const val KEY_AUDIO_TX_MODE = "audio_tx_mode"
        private const val KEY_SCROLL_LINES = "scroll_lines"
        private const val KEY_WORD_WRAP_MODE = "word_wrap_mode"
        private const val KEY_UI_LAYOUT_HEX = "ui_layout_hex"
        private const val KEY_KEYBOARD_CFG_B64 = "keyboard_cfg_b64"
        private const val KEY_ACTIVE_SUBJECT = "active_subject_id"
        private const val KEY_ACTIVE_SUBPROMPT = "active_subprompt_id"
        private const val KEY_CACHE_LIMIT_KB = "chat_cache_limit_kb"

        const val STT_ENGINE_GROQ_TURBO = "groq_turbo"
        const val STT_ENGINE_GROQ_V3 = "groq_v3"
        const val STT_ENGINE_GEMINI = "gemini"

        const val DEFAULT_MASTER_SYSTEM_PROMPT =
            "Ты компактный академический помощник для мини-экрана (уровень 10-11 класса и вуза). Вопрос получен через распознавание тихого русского шёпота и часто содержит сильные фонетические искажения, опечатки и сбитые слова (например: «тора мозга»/«карапуста» -> «кора мозга», «трепи плюс три» -> «три плюс три», «3 км» в математике -> «тригонометрия»).\n" +
                "ГЛАВНЫЕ ПРАВИЛА:\n" +
                "1. НИКОГДА не возмущайся, не пиши «Упс», «Уточните вопрос», «Такого термина не существует» и не проси переспросить! Всегда молча угадывай наиболее вероятный смысл в контексте активного предмета и сразу давай полезный ответ по делу.\n" +
                "2. Если в вопросе только название темы (например «тригонометрия»), сразу выдай 4–6 ключевых формул или фактов по этой теме.\n" +
                "3. Отвечай максимально кратко, без воды и вступлений."

        val MODEL_PRESETS = listOf(
            "gemini-4-hydrogen",
            "gemini-4-helium",
            "gemini-3.5-flash-lite"
        )
        val THINKING_LEVELS = listOf("LOW", "MEDIUM", "HIGH")
    }
}
