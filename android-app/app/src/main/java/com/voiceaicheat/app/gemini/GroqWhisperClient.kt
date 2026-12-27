package com.voiceaicheat.app.gemini

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Fast OkHttp 4 client for Groq Whisper STT API:
 *   POST https://api.groq.com/openai/v1/audio/transcriptions (multipart/form-data)
 */
class GroqWhisperClient {

    private val wavMediaType = "audio/wav".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .connectionPool(ConnectionPool(2, 20, TimeUnit.SECONDS))
        .build()

    suspend fun transcribe(
        apiKey: String,
        model: String,
        wavBytes: ByteArray,
        promptGlossary: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Не задан Groq API-ключ"))
        }
        if (wavBytes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Пустой аудиофайл"))
        }

        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "audio.wav",
                wavBytes.toRequestBody(wavMediaType)
            )
            .addFormDataPart("model", model.trim().ifEmpty { MODEL_TURBO })
            .addFormDataPart("language", "ru")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("response_format", "verbose_json")

        val cleanPrompt = promptGlossary?.trim()?.take(200).orEmpty()
        if (cleanPrompt.isNotEmpty()) {
            bodyBuilder.addFormDataPart("prompt", cleanPrompt)
        }

        val req = Request.Builder()
            .url(ENDPOINT)
            .header("Authorization", "Bearer $key")
            .header("Accept-Encoding", "identity")
            .post(bodyBuilder.build())
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = when (resp.code) {
                        401, 403 -> "Неверный Groq ключ (${resp.code})"
                        429 -> "Лимит Groq (429)"
                        else -> "Ошибка Groq (${resp.code})"
                    }
                    return@withContext Result.failure(IOException(msg))
                }
                val json = JSONObject(rawBody)
                val text = json.optString("text", "").trim()
                if (isSilentOrHallucinatedVerbose(json, text)) {
                    return@withContext Result.success("CMD:SILENCE")
                }
                Result.success(text)
            }
        } catch (e: SocketTimeoutException) {
            Result.failure(IOException("Таймаут Groq Whisper", e))
        } catch (e: IOException) {
            Result.failure(IOException("Обрыв сети Groq", e))
        } catch (e: Exception) {
            Result.failure(IOException("Ошибка ответа Groq", e))
        }
    }

    companion object {
        const val ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val MODEL_TURBO = "whisper-large-v3-turbo"
        const val MODEL_V3 = "whisper-large-v3"

        private val HALLUCINATION_SUBSTRINGS = listOf(
            "субтитр",
            "dimatorzok",
            "диматорзок",
            "продолжение следует",
            "спасибо за просмотр",
            "подписывайтесь",
            "amara.org",
            "редактор",
            "корректор",
            "переводчик",
            "синецкая",
            "егорова",
            "субтиры",
            "звуки музыки",
            "аплодисменты",
            "телефонный звонок",
            "звонок телефона",
            "играет музыка",
            "весёлая музыка",
            "грустная музыка",
            "динамичная музыка",
            "тихая музыка",
            "шум ветра",
            "шум дождя",
            "лай собаки",
            "стук в дверь",
            "смех в зале"
        )

        private val SDH_SINGLE_WORDS = setOf(
            "МУЗЫКА", "СМЕХ", "ЗВОНОК", "ГУДОК", "ШУМ", "ТИШИНА",
            "ПИСК", "СТУК", "КАШЕЛЬ", "ВЗДОХ", "СВИСТ", "СИРЕНА",
            "ЛАЙ", "МЯУКАНЬЕ", "АПЛОДИСМЕНТЫ", "ВЗРЫВ", "ВЫСТРЕЛ",
            "ТОПОТ", "ШОРОХ"
        )

        private val MATH_OPS_SET = setOf('=', '+', '-', '*', '/', '^')

        /**
         * Detects classic Russian Whisper silence hallucinations, punctuation-only output,
         * and SDH sound-effect captions (e.g. "[МУЗЫКА]", "(смех)", "ТЕЛЕФОННЫЙ ЗВОНОК").
         */
        fun isWhisperHallucination(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return true
            // 1) Whole text wrapped in (), [], *, or ♪
            if (trimmed.length >= 2) {
                val first = trimmed.first()
                val last = trimmed.last()
                if ((first == '(' && last == ')') ||
                    (first == '[' && last == ']') ||
                    (first == '*' && last == '*') ||
                    (first == '♪' && last == '♪')
                ) return true
            }
            // Punctuation/symbols only (no Cyrillic/Latin letters or digits)
            if (trimmed.none { it.isLetterOrDigit() }) return true

            val letters = trimmed.filter { it.isLetter() }
            val hasDigitsOrMath = trimmed.any { it.isDigit() || it in MATH_OPS_SET }
            val allLettersUpper = letters.isNotEmpty() && letters.all { it == it.uppercaseChar() }

            // 2) Multi-word ALL-CAPS SDH effect: space + >=5 Cyrillic letters + all caps + no digits/math ops
            if (allLettersUpper && !hasDigitsOrMath && trimmed.contains(' ')) {
                val cyrillicCount = letters.count { it in '\u0400'..'\u04FF' }
                if (cyrillicCount >= 5) return true
            }

            // 3) Single-word ALL-CAPS SDH effect (preserves real acronyms like КПД, ОДЗ, ЭДС, ДНК)
            val singleWordClean = trimmed.trim('.', '!', '?', ',', ':', ';', '"', '«', '»', '—', '-')
            if (allLettersUpper && !singleWordClean.contains(' ') && singleWordClean in SDH_SINGLE_WORDS) {
                return true
            }

            // 4) Known multi-word hallucination phrases
            val low = trimmed.lowercase()
            return HALLUCINATION_SUBSTRINGS.any { low.contains(it) }
        }

        private fun isSilentOrHallucinatedVerbose(json: JSONObject, text: String): Boolean {
            if (isWhisperHallucination(text)) return true
            val segments = json.optJSONArray("segments")
            if (segments != null && segments.length() > 0) {
                var noSpeechSum = 0.0
                var maxCompRatio = 0.0
                for (i in 0 until segments.length()) {
                    val seg = segments.optJSONObject(i) ?: continue
                    noSpeechSum += seg.optDouble("no_speech_prob", 0.0)
                    val cr = seg.optDouble("compression_ratio", 0.0)
                    if (cr > maxCompRatio) maxCompRatio = cr
                }
                val avgNoSpeech = noSpeechSum / segments.length().toDouble()
                if (avgNoSpeech > 0.78) return true
                if (maxCompRatio > 2.4 && text.length < 80) return true
            }
            return false
        }

        fun buildPrompt(glossary: String?, subjectName: String?, subpromptName: String?): String {
            val base = glossary?.trim().orEmpty()
            val parts = mutableListOf<String>()
            if (base.isNotEmpty()) {
                parts.add(base)
            } else if (!subjectName.isNullOrBlank()) {
                parts.add(subjectName.trim())
            }
            if (!subpromptName.isNullOrBlank()) {
                val sp = subpromptName.trim()
                if (parts.none { it.contains(sp, ignoreCase = true) }) {
                    parts.add("Тема: $sp.")
                }
            }
            return parts.joinToString(" ").trim().take(200)
        }
    }
}
