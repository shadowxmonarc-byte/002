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
                if (finished) return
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
                                    sanitizeServerErrorMessage(
                                        json.optString("message", "AI response failed.")
                                    )
                                )
                            )
                            close()
                        }
                    }
                } catch (e: Exception) {
                    finished = true
                    trySend(ChatStreamEvent.Error(e.message ?: "Malformed AI response."))
                    close()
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
                    finished = true
                    val msg = when {
                        t != null -> friendlyConnectionError(clean, t)
                        response != null -> {
                            val bodyHint = try {
                                val rawBody = response.body?.string().orEmpty().trim()
                                if (rawBody.startsWith("{")) {
                                    JSONObject(rawBody).optString("error").ifBlank { "" }
                                } else {
                                    ""
                                }
                            } catch (_: Exception) {
                                ""
                            }
                            if (bodyHint.isNotBlank()) {
                                "Backend error (HTTP ${response.code}): ${sanitizeServerErrorMessage(bodyHint)}"
                            } else {
                                "Backend error (HTTP ${response.code}). Check Backend URL in Settings."
                            }
                        }
                        else -> "Unable to reach 002 backend. Check Backend URL in Settings."
                    }
                    trySend(ChatStreamEvent.Error(msg))
                    close()
                }
            }
        }

        val source = try {
            factory.newEventSource(request, listener)
        } catch (t: Throwable) {
            trySend(ChatStreamEvent.Error(friendlyConnectionError(clean, t)))
            close()
            awaitClose {}
            return@callbackFlow
        }
        awaitClose {
            finished = true
            source.cancel()
        }
    }

    companion object {
        const val MISSING_URL_ERROR =
            "Backend URL is not configured. Open Settings and enter your deployed https:// URL or your PC's Wi-Fi IP (e.g., http://192.168.1.50:3000)."

        const val EMULATOR_LOOPBACK_ERROR =
            "10.0.2.2 only works inside the Android Emulator. On a real phone, enter your deployed https:// backend URL or your PC's Wi-Fi IPv4 (e.g., http://192.168.1.50:3000)."

        const val LOCALHOST_ON_PHONE_ERROR =
            "localhost / 127.0.0.1 points to this phone itself. Enter your deployed https:// backend URL or your PC's Wi-Fi IPv4 (e.g., http://192.168.1.50:3000)."

        const val PLACEHOLDER_HOST_ERROR =
            "Placeholder URL detected (do not use 'x' or 'your-app'). Enter a deployed https:// URL or your PC's real numeric Wi-Fi IPv4 (e.g., http://192.168.1.50:3000)."

        fun sanitizeServerErrorMessage(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "AI response failed. Please try again."
            if (trimmed.contains("httpMeta", ignoreCase = true)) {
                return when {
                    trimmed.contains("401") ->
                        "Gemini API authentication failed (401). Check GEMINI_API_KEY on your Render backend (use a valid Google AI Studio API key starting with 'AIza') and redeploy."
                    trimmed.contains("403") ->
                        "Gemini API permission denied (403). Verify GEMINI_API_KEY is enabled for Gemini API on your backend."
                    trimmed.contains("400") ->
                        "Gemini API request rejected (400). Verify GEMINI_API_KEY on your backend has no extra quotes or spaces."
                    trimmed.contains("429") ->
                        "Gemini API rate limit or quota reached (429). Please wait a moment and try again."
                    else ->
                        "Gemini API error. Check Render backend logs and GEMINI_API_KEY configuration."
                }
            }
            return trimmed
                .replace(Regex("AIza[0-9A-Za-z_-]{10,}"), "[REDACTED_KEY]")
                .replace(Regex("AQ\\.[0-9A-Za-z_.-]{10,}"), "[REDACTED_TOKEN]")
        }

        private val IPV4_ATTEMPT_REGEX = Regex("^[0-9.]+$")
        private val IPV4_STRICT_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

        fun defaultBackendUrl(): String = if (isAndroidEmulator()) "http://10.0.2.2:3000" else ""

        fun isPlaceholderHost(normalizedUrl: String): Boolean {
            val lower = normalizedUrl.lowercase()
            return Regex("://\\d+\\.\\d+\\.\\d+\\.x(:|/|$)").containsMatchIn(lower) ||
                Regex("://\\d+\\.\\d+\\.x\\.x(:|/|$)").containsMatchIn(lower) ||
                lower.contains("your-server") ||
                lower.contains("your-app.run.app") ||
                lower.contains("example.com")
        }

        fun validationError(rawOrNormalizedUrl: String): String? {
            val trimmed = rawOrNormalizedUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return MISSING_URL_ERROR
            if (trimmed.any { it.isWhitespace() }) {
                return "Backend URL cannot contain spaces. Check the URL in Settings."
            }

            val normalized = normalizeBackendUrl(trimmed)
            if (!normalized.startsWith("http://", ignoreCase = true) &&
                !normalized.startsWith("https://", ignoreCase = true)
            ) {
                return "Backend URL must start with http:// or https://."
            }

            if (isPlaceholderHost(normalized)) return PLACEHOLDER_HOST_ERROR

            // Strictly parse authority/host/port before okhttp/URI quirks accept trailing dots
            val afterScheme = normalized.substringAfter("://")
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            if (authority.isEmpty()) {
                return "Invalid backend URL: missing server host or IP address."
            }
            if (authority.contains('@')) {
                return "Invalid backend URL: do not include credentials in the URL."
            }

            val host: String
            val portStr: String?
            if (authority.startsWith("[")) {
                val closeIdx = authority.indexOf(']')
                if (closeIdx <= 1) {
                    return "Invalid IPv6 address in Backend URL."
                }
                host = authority.substring(0, closeIdx + 1)
                val rest = authority.substring(closeIdx + 1)
                portStr = when {
                    rest.isEmpty() -> null
                    rest.startsWith(":") -> rest.substring(1)
                    else -> return "Invalid backend URL format near '$rest'."
                }
            } else {
                val colonIdx = authority.indexOf(':')
                if (colonIdx != -1) {
                    if (authority.indexOf(':', colonIdx + 1) != -1) {
                        return "Invalid backend URL: too many ':' characters in host."
                    }
                    host = authority.substring(0, colonIdx)
                    portStr = authority.substring(colonIdx + 1)
                } else {
                    host = authority
                    portStr = null
                }
            }

            if (host.isEmpty()) {
                return "Invalid backend URL: missing server host or IP address."
            }
            if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
                return "Invalid host '$host': remove extra or trailing dots (e.g., http://192.168.1.50:3000)."
            }

            if (portStr != null) {
                val portNum = portStr.toIntOrNull()
                if (portNum == null || portNum !in 1..65535) {
                    return "Invalid port '$portStr' in Backend URL. Use a number from 1 to 65535 (usually 3000)."
                }
            }

            if (!host.startsWith("[") && IPV4_ATTEMPT_REGEX.matches(host)) {
                val match = IPV4_STRICT_REGEX.matchEntire(host)
                    ?: return "Invalid IP address '$host'. Enter 4 numbers from 0–255 (e.g., 192.168.1.50)."
                for (i in 1..4) {
                    val octet = match.groupValues[i].toIntOrNull()
                    if (octet == null || octet !in 0..255) {
                        return "Invalid IP address '$host': each number must be between 0 and 255."
                    }
                }
            } else if (!host.startsWith("[")) {
                val lowerHost = host.lowercase()
                if (lowerHost != "localhost" && !lowerHost.contains('.')) {
                    return "Invalid host '$host'. Enter a full domain (https://...) or IPv4 address (e.g., http://192.168.1.50:3000)."
                }
                val invalidLabel = host.split('.').any { label ->
                    label.isEmpty() || label.startsWith("-") || label.endsWith("-") ||
                        !Regex("^[A-Za-z0-9-]+$").matches(label)
                }
                if (invalidLabel) {
                    return "Invalid domain name '$host' in Backend URL."
                }
            }

            val parsed = try {
                java.net.URI(normalized)
            } catch (_: Exception) {
                null
            }
            if (parsed == null || parsed.host.isNullOrBlank()) {
                return "Invalid backend URL '$normalized'. Check the format in Settings."
            }

            val lowerHost = host.lowercase()
            if (lowerHost == "10.0.2.2" && !isAndroidEmulator()) {
                return EMULATOR_LOOPBACK_ERROR
            }
            if ((lowerHost == "localhost" || lowerHost == "127.0.0.1") && !isAndroidEmulator()) {
                return LOCALHOST_ON_PHONE_ERROR
            }

            return null
        }

        fun normalizeBackendUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }
            if (trimmed.contains("://")) {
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
                    "HTTP blocked for $baseUrl. Use https:// or a debug APK build."
                error is SocketTimeoutException || error is ConnectException ->
                    "Cannot reach $baseUrl. Verify the backend server is running and update Backend URL in Settings."
                error is UnknownHostException ->
                    "Cannot resolve host in $baseUrl. Check your internet connection or Backend URL in Settings."
                else -> raw.ifBlank { "Unable to reach $baseUrl. Check Backend URL in Settings." }
            }
        }
    }
}
