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
            .addFormDataPart("response_format", "json")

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
                val text = JSONObject(rawBody).optString("text", "").trim()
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
