package com.voiceaicheat.app.gemini

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class GeneratedSubprompt(
    val shortName: String,
    val instruction: String
)

/**
 * Direct HTTPS client for Gemini v1beta REST API:
 *   POST https://generativelanguage.googleapis.com/v1beta/models/{model}:streamGenerateContent?alt=sse
 *
 * Keeps API keys strictly in memory/EncryptedSharedPreferences on device.
 */
class GeminiStreamingClient {

    private val baseSystemRule =
        "Ты компактная шпаргалка на OLED-экране 128x64. Отвечай на русском языке максимально кратко, точно и по делу, без воды и вступлений. Ключевые термины, формулы и выводы выделяй **жирным**. Не используй Markdown-таблицы и лишние символы."

    suspend fun streamAnswer(
        apiKey: String,
        model: String,
        thinkingLevel: String,
        subjectName: String?,
        subjectPrompt: String?,
        subpromptInstruction: String?,
        questionText: String? = null,
        wavBytes: ByteArray? = null,
        onChunk: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Не задан Gemini API-ключ в Настройках"))
        }

        val systemBuilder = StringBuilder(baseSystemRule)
        if (!subjectName.isNullOrBlank()) systemBuilder.append("\nПредмет: ").append(subjectName)
        if (!subjectPrompt.isNullOrBlank()) systemBuilder.append("\n").append(subjectPrompt)
        if (!subpromptInstruction.isNullOrBlank()) systemBuilder.append("\nИнструкция: ").append(subpromptInstruction)

        val parts = JSONArray()
        if (wavBytes != null && wavBytes.isNotEmpty()) {
            val inline = JSONObject()
                .put("mime_type", "audio/wav")
                .put("data", Base64.encodeToString(wavBytes, Base64.NO_WRAP))
            parts.put(JSONObject().put("inline_data", inline))
            parts.put(JSONObject().put("text", questionText ?: "Ответь на голосовой вопрос."))
        } else {
            parts.put(JSONObject().put("text", questionText ?: ""))
        }

        val genCfg = JSONObject()
            .put("thinkingConfig", JSONObject().put("thinkingLevel", thinkingLevel.uppercase()))

        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemBuilder.toString()))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", genCfg)

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model}:streamGenerateContent?alt=sse&key=$apiKey")
        var conn: HttpURLConnection? = null
        try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15000
                readTimeout = 45000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "text/event-stream")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader()?.readText()?.take(240) ?: "HTTP $code"
                return@withContext Result.failure(RuntimeException("Gemini HTTP $code: $errBody"))
            }

            val fullText = StringBuilder()
            val pendingBuf = StringBuilder()

            fun flushPending(force: Boolean) {
                val bytes = pendingBuf.toString().toByteArray(Charsets.UTF_8)
                if (bytes.isEmpty()) return
                if (force || bytes.size >= 48) {
                    val str = pendingBuf.toString()
                    // Try splitting at last space/newline if not forced so words don't chop mid-stream
                    val cut = if (!force && str.length > 20) {
                        maxOf(str.lastIndexOf(' '), str.lastIndexOf('\n'))
                    } else {
                        -1
                    }
                    if (cut > 0) {
                        onChunk(str.substring(0, cut + 1))
                        pendingBuf.delete(0, cut + 1)
                    } else {
                        onChunk(str)
                        pendingBuf.clear()
                    }
                }
            }

            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val l = line ?: continue
                    if (!l.startsWith("data:")) continue
                    val jsonStr = l.removePrefix("data:").trim()
                    if (jsonStr.isEmpty() || jsonStr == "[DONE]") continue
                    val delta = extractTextFromJson(jsonStr)
                    if (delta.isNotEmpty()) {
                        fullText.append(delta)
                        pendingBuf.append(delta)
                        flushPending(force = false)
                    }
                }
            }
            flushPending(force = true)
            Result.success(fullText.toString())
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Fast audio transcription tailored to active subject terminology (for VERIFY mode).
     */
    suspend fun transcribeWhisper(
        apiKey: String,
        sttModel: String,
        subjectName: String?,
        wavBytes: ByteArray
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Не задан Gemini API-ключ"))
        }
        val hint = if (!subjectName.isNullOrBlank()) "Контекст и термины предмета: $subjectName." else ""
        val prompt = "Расшифруй речь максимально точно (возможен тихий шёпот). Верни ТОЛЬКО текст вопроса без комментариев. $hint"
        callGenerateOnce(apiKey, sttModel, prompt, wavBytes)
    }

    /**
     * Converts a voice-dictated instruction into a concise subprompt name (<=18 chars) and instruction.
     */
    suspend fun createSubpromptFromVoice(
        apiKey: String,
        model: String,
        subjectName: String?,
        wavBytes: ByteArray
    ): Result<GeneratedSubprompt> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Не задан Gemini API-ключ"))
        }
        val prompt = "На основе голосовой записи сформулируй новый подпромпт для предмета «${subjectName ?: "Общий"}». " +
            "Ответь СТРОГО двумя строками:\n" +
            "1) Короткое название (до 18 символов, без кавычек)\n" +
            "2) Чёткая инструкция для ИИ (1–2 предложения)."

        val raw = callGenerateOnce(apiKey, model, prompt, wavBytes)
        raw.map { txt ->
            val lines = txt.lines().map { it.trim().trimStart('1', '2', ')', '.', '-', ' ') }.filter { it.isNotEmpty() }
            val shortName = (lines.firstOrNull() ?: "Новый подпромпт").take(18)
            val instruction = lines.drop(1).joinToString(" ").ifBlank { txt.trim() }
            GeneratedSubprompt(shortName, instruction)
        }
    }

    private fun callGenerateOnce(
        apiKey: String,
        model: String,
        promptText: String,
        wavBytes: ByteArray
    ): Result<String> {
        val inline = JSONObject()
            .put("mime_type", "audio/wav")
            .put("data", Base64.encodeToString(wavBytes, Base64.NO_WRAP))
        val parts = JSONArray()
            .put(JSONObject().put("inline_data", inline))
            .put(JSONObject().put("text", promptText))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=$apiKey")
        var conn: HttpURLConnection? = null
        return try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader()?.readText()?.take(240) ?: "HTTP $code"
                return Result.failure(RuntimeException("Gemini HTTP $code: $errBody"))
            }
            val resp = conn.inputStream.bufferedReader().readText()
            Result.success(extractTextFromJson(resp).trim())
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractTextFromJson(jsonStr: String): String {
        return try {
            val root = JSONObject(jsonStr)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.getJSONObject(0).optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (!part.optBoolean("thought", false)) {
                    sb.append(part.optString("text", ""))
                }
            }
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }
}
