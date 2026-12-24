package com.companion.zero02.network

import android.os.Build
import com.companion.zero02.data.ChatMessage
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import com.companion.zero02.data.VoiceOption
import com.companion.zero02.data.defaultVoices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

sealed class ChatStreamEvent {
    data class Delta(val text: String) : ChatStreamEvent()
    data class Expression(
        val expression: FacialExpression,
        val mood: ConversationMood?
    ) : ChatStreamEvent()
    data class Done(
        val fullText: String,
        val expression: FacialExpression?,
        val mood: ConversationMood?
    ) : ChatStreamEvent()
    data class Error(val message: String) : ChatStreamEvent()
}

data class BackendHealth(
    val ok: Boolean,
    val geminiConfigured: Boolean,
    val characterGlbExists: Boolean,
    val message: String
)

class CompanionApiClient {
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun checkHealth(baseUrl: String): BackendHealth = withContext(Dispatchers.IO) {
        val clean = normalizeBackendUrl(baseUrl)
        validationError(clean)?.let { msg ->
            return@withContext BackendHealth(
                ok = false,
                geminiConfigured = false,
                characterGlbExists = false,
                message = msg
            )
        }
        try {
            val req = Request.Builder().url("$clean/api/health").get().build()
            httpClient.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    return@withContext BackendHealth(false, false, false, "HTTP ${res.code} from $clean")
                }
                val json = JSONObject(body)
                BackendHealth(
                    ok = json.optString("status") == "ok",
                    geminiConfigured = json.optBoolean("geminiConfigured", false),
                    characterGlbExists = json.optBoolean("characterGlbExists", false),
                    message = if (json.optBoolean("geminiConfigured", false)) {
                        "Connected (Gemini API ready)"
                    } else {
                        "Connected — set GEMINI_API_KEY in backend Secrets"
                    }
                )
            }
        } catch (e: Exception) {
            BackendHealth(false, false, false, friendlyConnectionError(clean, e))
        }
    }

    suspend fun fetchVoices(baseUrl: String): List<VoiceOption> = withContext(Dispatchers.IO) {
        val clean = normalizeBackendUrl(baseUrl)
        if (validationError(clean) != null) return@withContext defaultVoices()
        try {
            val req = Request.Builder().url("$clean/api/voices").get().build()
            httpClient.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (body.isBlank()) return@withContext defaultVoices()
                val arr = JSONObject(body).optJSONArray("voices") ?: return@withContext defaultVoices()
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        add(
                            VoiceOption(
                                id = obj.optString("id"),
                                displayName = obj.optString("displayName", obj.optString("id")),
                                gender = obj.optString("gender", "neutral"),
                                languageCode = obj.optString("languageCode", "en-US"),
                                description = obj.optString("description", "")
                            )
                        )
                    }
                }.ifEmpty { defaultVoices() }
            }
        } catch (_: Exception) {
            defaultVoices()
        }
    }

    suspend fun fetchHistory(baseUrl: String, sessionId: String): List<ChatMessage> =
        withContext(Dispatchers.IO) {
            val clean = normalizeBackendUrl(baseUrl)
            if (validationError(clean) != null) return@withContext emptyList()
            try {
                val req = Request.Builder()
                    .url("$clean/api/chat/history?sessionId=$sessionId")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@withContext emptyList()
                    val json = JSONObject(res.body?.string().orEmpty())
                    val turns = json.optJSONArray("turns") ?: return@withContext emptyList()
                    buildList {
                        for (i in 0 until turns.length()) {
                            val t = turns.getJSONObject(i)
                            add(
                                ChatMessage(
                                    id = "hist-$i-${t.optLong("timestamp")}",
                                    isUser = t.optString("role") == "user",
                                    text = t.optString("text"),
                                    timestampMillis = t.optLong("timestamp", System.currentTimeMillis()),
                                    source = t.optString("source", "text")
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

    suspend fun clearHistory(baseUrl: String, sessionId: String): Boolean =
        withContext(Dispatchers.IO) {
            val clean = normalizeBackendUrl(baseUrl)
            if (validationError(clean) != null) return@withContext false
            try {
                val body = JSONObject().put("sessionId", sessionId).toString().toRequestBody(jsonMediaType)
                val req = Request.Builder().url("$clean/api/chat/clear").post(body).build()
                httpClient.newCall(req).execute().use { it.isSuccessful }
            } catch (_: Exception) {
                false
            }
        }

    fun streamChat(
        baseUrl: String,
        sessionId: String,
        message: String,
        persona: String,
        screenFrameBase64: String?
    ): Flow<ChatStreamEvent> = callbackFlow {
        val clean = normalizeBackendUrl(baseUrl)
        validationError(clean)?.let { msg ->
            trySend(ChatStreamEvent.Error(msg))
            close()
            awaitClose {}
            return@callbackFlow
        }
        val payload = JSONObject().apply {
            put("sessionId", sessionId)
            put("message", message)
            if (persona.isNotBlank()) put("persona", persona)
            if (!screenFrameBase64.isNullOrBlank()) put("screenFrameBase64", screenFrameBase64)
        }

        val request = Request.Builder()
            .url("$clean/api/chat/stream")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Accept", "text/event-stream")
            .build()

        var finished = false
        val factory = EventSources.createFactory(httpClient)
        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String
            ) {
                try {
                    val json = JSONObject(data)
                    when (json.optString("type")) {
                        "delta" -> {
                            val text = json.optString("text")
                            if (text.isNotEmpty()) {
                                trySend(ChatStreamEvent.Delta(text))
                            }
                        }
                        "expression" -> {
                            val exprRaw = json.optString("expression")
                            val moodRaw = json.optString("mood")
                            val mood = if (moodRaw.isNotBlank()) ConversationMood.fromId(moodRaw) else null
                            if (exprRaw.isNotBlank()) {
                                trySend(
                                    ChatStreamEvent.Expression(
                                        expression = FacialExpression.fromId(exprRaw),
                                        mood = mood
                                    )
                                )
                            }
                        }
                        "done" -> {
                            finished = true
                            val exprRaw = json.optString("expression")
                            val moodRaw = json.optString("mood")
                            val expr = if (exprRaw.isNotBlank()) FacialExpression.fromId(exprRaw) else null
                            val mood = if (moodRaw.isNotBlank()) ConversationMood.fromId(moodRaw) else null
                            trySend(ChatStreamEvent.Done(json.optString("fullText"), expr, mood))
                            close()
                        }
                        "error" -> {
                            finished = true
                            trySend(
                                ChatStreamEvent.Error(
                                    json.optString("message", "AI response failed.")
                                )
                            )
                            close()
                        }
                    }
                } catch (e: Exception) {
                    trySend(ChatStreamEvent.Error(e.message ?: "Malformed AI response."))
                }
            }

            override fun onClosed(eventSource: EventSource) {
                if (!finished) {
                    finished = true
                    trySend(ChatStreamEvent.Error("Response stream ended before completing. Please try again."))
                    close()
                }
            }

            override fun onFailure(
                eventSource: EventSource,
                t: Throwable?,
                response: Response?
            ) {
                if (!finished) {
                    val msg = when {
                        t != null -> friendlyConnectionError(clean, t)
                        response != null -> "Backend error (HTTP ${response.code}). Check Backend URL in Settings."
                        else -> "Unable to reach 002 backend. Check Backend URL in Settings."
                    }
                    trySend(ChatStreamEvent.Error(msg))
                    close()
                }
            }
        }

        val source = factory.newEventSource(request, listener)
        awaitClose { source.cancel() }
    }

    companion object {
        const val EMULATOR_LOOPBACK_ERROR =
            "10.0.2.2 sirf Android Emulator ke liye hai. Real phone par Settings me live https:// backend URL daalo, ya PC ka real Wi-Fi IP number daalo (jaise http://192.168.1.50:3000 — 'x' mat likho)."

        const val PLACEHOLDER_HOST_ERROR =
            "Aapne example URL copy kar diya hai ('x' ya 'your-app' invalid hai). Settings me live deployed https:// URL daalo, ya PC ke ipconfig se real numeric Wi-Fi IP daalo (jaise http://192.168.1.50:3000)."

        fun isPlaceholderHost(normalizedUrl: String): Boolean {
            val lower = normalizedUrl.lowercase()
            return Regex("://\\d+\\.\\d+\\.\\d+\\.x(:|/|$)").containsMatchIn(lower) ||
                Regex("://\\d+\\.\\d+\\.x\\.x(:|/|$)").containsMatchIn(lower) ||
                lower.contains("your-server") ||
                lower.contains("your-app.run.app")
        }

        fun validationError(normalizedUrl: String): String? = when {
            isEmulatorOnlyLoopbackOnPhysicalDevice(normalizedUrl) -> EMULATOR_LOOPBACK_ERROR
            isPlaceholderHost(normalizedUrl) -> PLACEHOLDER_HOST_ERROR
            else -> null
        }

        fun normalizeBackendUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return "http://10.0.2.2:3000"
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }
            val lower = trimmed.lowercase()
            val isLocalHost = lower.startsWith("localhost") ||
                lower.startsWith("127.") ||
                lower.startsWith("10.") ||
                lower.startsWith("192.168.") ||
                Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(lower)
            return if (isLocalHost) "http://$trimmed" else "https://$trimmed"
        }

        fun isAndroidEmulator(): Boolean {
            return Build.FINGERPRINT.startsWith("generic") ||
                Build.FINGERPRINT.startsWith("unknown") ||
                Build.MODEL.contains("google_sdk") ||
                Build.MODEL.contains("Emulator") ||
                Build.MODEL.contains("Android SDK built for x86") ||
                Build.MANUFACTURER.contains("Genymotion") ||
                Build.HARDWARE.contains("goldfish") ||
                Build.HARDWARE.contains("ranchu") ||
                Build.PRODUCT.contains("sdk_gphone") ||
                Build.PRODUCT.contains("emulator")
        }

        fun isEmulatorOnlyLoopbackOnPhysicalDevice(normalizedUrl: String): Boolean {
            return normalizedUrl.contains("://10.0.2.2") && !isAndroidEmulator()
        }

        fun friendlyConnectionError(baseUrl: String, error: Throwable): String {
            validationError(baseUrl)?.let { return it }
            val raw = error.message.orEmpty()
            return when {
                raw.contains("CLEARTEXT", ignoreCase = true) ->
                    "HTTP blocked for $baseUrl. Use https:// or rebuild with debug network config."
                error is SocketTimeoutException || error is ConnectException ->
                    "Cannot reach $baseUrl. Make sure the server is running and update Backend URL in Settings."
                error is UnknownHostException ->
                    "Invalid backend host in $baseUrl. Check your internet or Backend URL in Settings."
                else -> raw.ifBlank { "Unable to reach $baseUrl. Check Backend URL in Settings." }
            }
        }
    }
}
