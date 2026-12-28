package com.voiceaicheat.app.gemini

import android.util.Base64
import com.voiceaicheat.app.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

data class GeneratedSubprompt(
    val shortName: String,
    val instruction: String
)

data class StreamResult(
    val fullText: String,
    val modelUsed: String,
    val ttftMs: Long,
    val isSilence: Boolean = false
)

class GeminiFriendlyException(
    val shortOledMessage: String,
    val httpCode: Int? = null,
    val retryableWithFallback: Boolean = false,
    cause: Throwable? = null
) : RuntimeException(shortOledMessage, cause)

/**
 * Real-time OkHttp 4 SSE client for Gemini v1beta REST API.
 * - Fresh socket retry over VPN (retryOnConnectionFailure = true)
 * - Live line-by-line readUtf8Line() streaming (~20-28 byte word-boundary flushes)
 * - Automatic 1-time fallback on 503/429/timeout/EOF before first token
 * - Strict human-readable Russian error messages (never raw JSON on OLED)
 */
class GeminiStreamingClient {

    private val jsonMediaType = "application/json; charset=UTF-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .connectionPool(ConnectionPool(2, 20, TimeUnit.SECONDS))
        .build()

    suspend fun streamAnswer(
        apiKey: String,
        primaryModel: String,
        fallbackModel: String,
        thinkingLevel: String,
        masterSystemPrompt: String?,
        subjectName: String?,
        subjectPrompt: String?,
        subpromptInstruction: String?,
        questionText: String? = null,
        wavBytes: ByteArray? = null,
        historyTurns: List<Pair<String, String>> = emptyList(),
        onStatus: (String) -> Unit = {},
        onTtft: (Long) -> Unit = {},
        onChunk: (String) -> Unit
    ): Result<StreamResult> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(GeminiFriendlyException("Не задан API-ключ"))
        }

        val firstModel = primaryModel.trim().ifEmpty { "gemini-4-hydrogen" }
        val backupModel = fallbackModel.trim().ifEmpty { "gemini-3.5-flash-lite" }

        val firstAttempt = streamSingleAttempt(
            apiKey = apiKey,
            model = firstModel,
            thinkingLevel = thinkingLevel,
            masterSystemPrompt = masterSystemPrompt,
            subjectName = subjectName,
            subjectPrompt = subjectPrompt,
            subpromptInstruction = subpromptInstruction,
            questionText = questionText,
            wavBytes = wavBytes,
            historyTurns = historyTurns,
            forceCloseSocket = false,
            ttftWatchdogMs = if (!backupModel.equals(firstModel, ignoreCase = true)) 9000L else 0L,
            onTtft = onTtft,
            onChunk = onChunk
        )

        if (firstAttempt.isSuccess) return@withContext firstAttempt

        val err = firstAttempt.exceptionOrNull()
        val canFallback = (err is GeminiFriendlyException && err.retryableWithFallback) &&
            !backupModel.equals(firstModel, ignoreCase = true)

        if (!canFallback) return@withContext firstAttempt

        val reasonLabel = when {
            err.httpCode != null -> "${err.httpCode}"
            err.shortOledMessage.contains("TTFT", ignoreCase = true) -> "9с TTFT"
            err.cause is SocketTimeoutException -> "Таймаут"
            else -> "Обрыв"
        }
        onStatus("$reasonLabel → Fallback ($backupModel)...")

        streamSingleAttempt(
            apiKey = apiKey,
            model = backupModel,
            thinkingLevel = thinkingLevel,
            masterSystemPrompt = masterSystemPrompt,
            subjectName = subjectName,
            subjectPrompt = subjectPrompt,
            subpromptInstruction = subpromptInstruction,
            questionText = questionText,
            wavBytes = wavBytes,
            historyTurns = historyTurns,
            forceCloseSocket = true, // Force fresh TCP/TLS socket after VPN drop
            ttftWatchdogMs = 0L,
            onTtft = onTtft,
            onChunk = onChunk
        )
    }

    private fun streamSingleAttempt(
        apiKey: String,
        model: String,
        thinkingLevel: String,
        masterSystemPrompt: String?,
        subjectName: String?,
        subjectPrompt: String?,
        subpromptInstruction: String?,
        questionText: String?,
        wavBytes: ByteArray?,
        historyTurns: List<Pair<String, String>> = emptyList(),
        forceCloseSocket: Boolean,
        ttftWatchdogMs: Long,
        onTtft: (Long) -> Unit,
        onChunk: (String) -> Unit
    ): Result<StreamResult> {
        val masterRule = masterSystemPrompt?.trim()?.takeIf { it.isNotEmpty() }
            ?: SettingsStore.DEFAULT_MASTER_SYSTEM_PROMPT
        val systemBuilder = StringBuilder(masterRule)
        if (!subjectName.isNullOrBlank()) systemBuilder.append("\nПредмет: ").append(subjectName)
        if (!subjectPrompt.isNullOrBlank()) systemBuilder.append("\n").append(subjectPrompt)
        if (!subpromptInstruction.isNullOrBlank()) systemBuilder.append("\nИнструкция: ").append(subpromptInstruction)
        // Always append immutable rendering protocol suffix (prevents old cached prompts from breaking renderers)
        systemBuilder.append("\n\n").append(RENDER_PROTOCOL_SUFFIX)
        if (wavBytes != null && wavBytes.isNotEmpty()) {
            systemBuilder.append("\nЕсли в аудио только тишина, шипение, клики или шум без речи — верни СТРОГО: CMD:SILENCE")
        }

        val parts = JSONArray()
        if (wavBytes != null && wavBytes.isNotEmpty()) {
            val inline = JSONObject()
                .put("mime_type", "audio/wav")
                .put("data", Base64.encodeToString(wavBytes, Base64.NO_WRAP))
            parts.put(JSONObject().put("inline_data", inline))
            parts.put(
                JSONObject().put(
                    "text",
                    questionText ?: "Ответь на голосовой вопрос. Если речи нет — верни СТРОГО: CMD:SILENCE"
                )
            )
        } else {
            parts.put(JSONObject().put("text", questionText ?: ""))
        }

        val contentsArray = JSONArray()
        historyTurns.takeLast(10).forEach { (role, text) ->
            val safeRole = if (role == "model") "model" else "user"
            if (text.isNotBlank()) {
                contentsArray.put(
                    JSONObject()
                        .put("role", safeRole)
                        .put("parts", JSONArray().put(JSONObject().put("text", text)))
                )
            }
        }
        contentsArray.put(JSONObject().put("role", "user").put("parts", parts))

        val bodyJson = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemBuilder.toString())))
            )
            .put("contents", contentsArray)

        // Pass thinkingConfig ONLY for gemini-4-* models (avoids HTTP 400 on fallback/flash-lite models)
        if (model.startsWith("gemini-4-", ignoreCase = true)) {
            val genCfg = JSONObject().put(
                "thinkingConfig",
                JSONObject().put(
                    "thinkingLevel",
                    when (thinkingLevel.lowercase()) {
                        "medium" -> "MEDIUM"
                        "high" -> "HIGH"
                        else -> "LOW"
                    }
                )
            )
            bodyJson.put("generationConfig", genCfg)
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model}:streamGenerateContent?alt=sse&key=$apiKey"
        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .header("Accept-Encoding", "identity")
        if (forceCloseSocket) {
            reqBuilder.header("Connection", "close")
        }

        val startMs = System.currentTimeMillis()
        var emittedAny = false
        var ttftMs = 0L
        val watchdogTriggered = java.util.concurrent.atomic.AtomicBoolean(false)
        val call = client.newCall(reqBuilder.build())
        val watchdogTimer = if (ttftWatchdogMs > 0L) {
            java.util.Timer(true).apply {
                schedule(object : java.util.TimerTask() {
                    override fun run() {
                        if (!emittedAny) {
                            watchdogTriggered.set(true)
                            call.cancel()
                        }
                    }
                }, ttftWatchdogMs)
            }
        } else null

        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val rawErr = response.body?.string().orEmpty()
                    return Result.failure(mapHttpError(response.code, rawErr))
                }

                val source = response.body?.source()
                    ?: return Result.failure(GeminiFriendlyException("Пустой ответ сети", retryableWithFallback = true))

                val fullText = StringBuilder()
                val pending = StringBuilder()
                var silenceChecked = false

                fun flushChunk(force: Boolean) {
                    val raw = pending.toString()
                    if (raw.isEmpty()) return

                    // Hold tiny prefix until we know it's not CMD:SILENCE
                    if (!silenceChecked) {
                        val trimmed = fullText.toString().trim()
                        if (trimmed.startsWith("CMD:SILENCE")) return
                        if (trimmed.length < 11 && !force && "CMD:SILENCE".startsWith(trimmed)) return
                        silenceChecked = true
                    }

                    val bytes = raw.toByteArray(Charsets.UTF_8)
                    if (!force && bytes.size < 10) return

                    val cut = if (!force && raw.length > 10) {
                        maxOf(raw.lastIndexOf(' '), raw.lastIndexOf('\n'))
                    } else {
                        -1
                    }
                    val toSend = if (cut > 0) {
                        val part = raw.substring(0, cut + 1)
                        pending.delete(0, cut + 1)
                        part
                    } else {
                        pending.clear()
                        raw
                    }

                    if (toSend.isNotEmpty()) {
                        if (!emittedAny) {
                            emittedAny = true
                            watchdogTimer?.cancel()
                            ttftMs = System.currentTimeMillis() - startMs
                            onTtft(ttftMs)
                        }
                        onChunk(toSend)
                    }
                }

                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") continue
                    val delta = extractTextFromJson(payload)
                    if (delta.isNotEmpty()) {
                        fullText.append(delta)
                        pending.append(delta)
                        flushChunk(force = false)
                    }
                }

                val finalText = fullText.toString().trim()
                if (finalText.isEmpty() && !emittedAny) {
                    return Result.failure(
                        GeminiFriendlyException("Обрыв потока ответа", retryableWithFallback = true)
                    )
                }
                if (finalText.contains("CMD:SILENCE")) {
                    return Result.success(StreamResult("", model, ttftMs, isSilence = true))
                }

                flushChunk(force = true)
                Result.success(StreamResult(fullText.toString(), model, ttftMs, isSilence = false))
            }
        } catch (e: SocketTimeoutException) {
            Result.failure(
                GeminiFriendlyException(
                    "Обрыв сети / таймаут",
                    retryableWithFallback = !emittedAny,
                    cause = e
                )
            )
        } catch (e: EOFException) {
            Result.failure(
                GeminiFriendlyException(
                    "Обрыв сети / VPN",
                    retryableWithFallback = !emittedAny,
                    cause = e
                )
            )
        } catch (e: IOException) {
            if (watchdogTriggered.get()) {
                Result.failure(
                    GeminiFriendlyException("TTFT таймаут (>9с)", retryableWithFallback = true, cause = e)
                )
            } else {
                Result.failure(
                    GeminiFriendlyException("Обрыв сети / VPN", retryableWithFallback = !emittedAny, cause = e)
                )
            }
        } catch (e: Exception) {
            Result.failure(GeminiFriendlyException("Ошибка запроса", cause = e))
        } finally {
            watchdogTimer?.cancel()
        }
    }

    suspend fun transcribeWhisper(
        apiKey: String,
        sttModel: String,
        wavBytes: ByteArray
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(GeminiFriendlyException("Не задан API-ключ"))
        }
        // Verbatim prompt WITHOUT leading jargon hints so STT doesn't hallucinate wrong terms
        val prompt = "Сделай дословную точную транскрипцию речи на русском языке. " +
            "Математические формулы записывай просто (например: x^2, y = 2x + 1). " +
            "Не додумывай слова и не добавляй комментарии — верни ТОЛЬКО услышанный текст. " +
            "Если в аудио только тишина, шипение, клики или неразборчивый шум без речи — верни СТРОГО: CMD:SILENCE"
        callGenerateOnce(apiKey, sttModel, prompt, wavBytes)
    }

    suspend fun createSubpromptFromVoice(
        apiKey: String,
        model: String,
        subjectName: String?,
        wavBytes: ByteArray
    ): Result<GeneratedSubprompt> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(GeminiFriendlyException("Не задан API-ключ"))
        }
        val prompt = "На основе голосовой записи сформулируй новый подпромпт для предмета «${subjectName ?: "Общий"}». " +
            "Ответь СТРОГО двумя строками:\n" +
            "1) Короткое название (до 18 символов, без кавычек)\n" +
            "2) Чёткая инструкция для ИИ (1–2 предложения)."

        callGenerateOnce(apiKey, model, prompt, wavBytes).map { txt ->
            val lines = txt.lines()
                .map { it.trim().trimStart('1', '2', ')', '.', '-', ' ') }
                .filter { it.isNotEmpty() }
            GeneratedSubprompt(
                shortName = (lines.firstOrNull() ?: "Новый подпромпт").take(18),
                instruction = lines.drop(1).joinToString(" ").ifBlank { txt.trim() }
            )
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

        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(jsonMediaType))
            .header("Accept-Encoding", "identity")
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return Result.failure(mapHttpError(resp.code, text))
                }
                Result.success(extractTextFromJson(text).trim())
            }
        } catch (e: IOException) {
            Result.failure(GeminiFriendlyException("Обрыв сети / VPN", retryableWithFallback = true, cause = e))
        } catch (e: Exception) {
            Result.failure(GeminiFriendlyException("Ошибка запроса", cause = e))
        }
    }

    private fun mapHttpError(code: Int, rawBody: String): GeminiFriendlyException {
        val statusText = try {
            JSONObject(rawBody).optJSONObject("error")?.optString("status", "").orEmpty()
        } catch (_: Exception) {
            ""
        }
        return when {
            code == 503 || statusText == "UNAVAILABLE" ->
                GeminiFriendlyException("Модель перегружена (503)", code, retryableWithFallback = true)
            code == 429 || statusText == "RESOURCE_EXHAUSTED" ->
                GeminiFriendlyException("Лимит запросов (429)", code, retryableWithFallback = true)
            code == 401 || code == 403 || rawBody.contains("API_KEY_INVALID", ignoreCase = true) ->
                GeminiFriendlyException("Неверный API-ключ", code, retryableWithFallback = false)
            code == 404 ->
                GeminiFriendlyException("Модель не найдена (404)", code, retryableWithFallback = true)
            code == 400 ->
                GeminiFriendlyException("Ошибка запроса (400)", code, retryableWithFallback = false)
            else ->
                GeminiFriendlyException("Ошибка Gemini ($code)", code, retryableWithFallback = code >= 500)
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

    companion object {
        const val RENDER_PROTOCOL_SUFFIX =
            "ПРОТОКОЛ ОТОБРАЖЕНИЯ НА OLED 128x64 (выполняй строго):\n" +
                "- Никакого Markdown: никаких **, __, #, `, * для выделения или списков.\n" +
                "- Никогда не пиши слово infinity — для бесконечности ВСЕГДА пиши \\infty.\n" +
                "- Каждую формулу LaTeX (\\frac, \\sqrt, ^{}, _{}, \\begin{cases}) пиши с новой отдельной строки.\n" +
                "- Для графика функции: сначала 2 строки таблицы из 5 точек ('x: ... | ...' и 'y: ... | ...'), затем с новой строки 'PLOT: основная_функция [; пунктирная_функция] @ xmin, xmax [| x=x0, y=y0]' (например: PLOT: (x-2)^(-3)+4 ; x^(-3) @ -2, 6 | x=2, y=4).\n" +
                "- Для любого неравенства методом интервалов сразу после корней выводи отдельной строкой (БЕЗ нумерации и БЕЗ кавычек): INTERVALS: [x1], (x2) | знаки слева направо через запятую | want=+ (где [x] — закрашенная точка для <=/>=, (x) — выколотая для </> или ОДЗ знаменателя). ВАЖНО: want=+ или want=- обязано строго соответствовать знаку неравенства ПОСЛЕ ВСЕХ преобразований (например, если умножили на -1 и <= превратилось в >=, то want=+, а не -!).\n" +
                "- Если нужно найти пересечение нескольких условий (ОДЗ и решение неравенства или система неравенств), рисуй параллельные оси отдельной строкой: SYSTEM_INTERVALS: ОДЗ: (-8; +\\infty) | Реш: (17; +\\infty)\n" +
                "- ЗАПРЕЩЕНО использовать \\begin{aligned}, \\begin{align}, \\begin{align*}, \\[, \\] и символ выравнивания &.\n" +
                "- Внутри директив INTERVALS: и SYSTEM_INTERVALS: пиши дроби простым видом (например 40/27), БЕЗ \\frac."
    }
}
