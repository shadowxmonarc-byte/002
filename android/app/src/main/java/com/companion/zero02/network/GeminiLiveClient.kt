package com.companion.zero02.network

import android.net.Uri
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

sealed class LiveSocketEvent {
    data object Ready : LiveSocketEvent()
    data class AudioOutput(val base64Pcm: String, val rms: Float) : LiveSocketEvent()
    data class InputTranscript(val text: String) : LiveSocketEvent()
    data class OutputTranscript(
        val text: String,
        val expression: FacialExpression?,
        val mood: ConversationMood?
    ) : LiveSocketEvent()
    data object Interrupted : LiveSocketEvent()
    data object TurnComplete : LiveSocketEvent()
    data class Error(val message: String) : LiveSocketEvent()
    data object Closed : LiveSocketEvent()
}

class GeminiLiveClient(
    private val httpClient: OkHttpClient,
    private val onEvent: (LiveSocketEvent) -> Unit
) {
    private var webSocket: WebSocket? = null

    fun connect(
        backendUrl: String,
        sessionId: String,
        voiceName: String,
        persona: String
    ) {
        disconnect()
        val normalizedHttp = CompanionApiClient.normalizeBackendUrl(backendUrl)
        if (CompanionApiClient.isEmulatorOnlyLoopbackOnPhysicalDevice(normalizedHttp)) {
            onEvent(LiveSocketEvent.Error(CompanionApiClient.EMULATOR_LOOPBACK_ERROR))
            return
        }
        val wsBase = toWebSocketBase(normalizedHttp)
        val uri = Uri.parse("$wsBase/ws/live").buildUpon()
            .appendQueryParameter("sessionId", sessionId)
            .appendQueryParameter("voice", voiceName)
            .apply {
                if (persona.isNotBlank()) {
                    appendQueryParameter("persona", persona)
                }
            }
            .build()
            .toString()

        val request = Request.Builder().url(uri).build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "ready" -> onEvent(LiveSocketEvent.Ready)
                        "audio" -> {
                            val data = json.optString("data")
                            val rms = json.optDouble("rms", 0.0).toFloat()
                            if (data.isNotEmpty()) {
                                onEvent(LiveSocketEvent.AudioOutput(data, rms))
                            }
                        }
                        "input_transcript" -> {
                            val t = json.optString("text")
                            if (t.isNotBlank()) onEvent(LiveSocketEvent.InputTranscript(t))
                        }
                        "output_transcript" -> {
                            val t = json.optString("text")
                            val exprRaw = json.optString("expression")
                            val moodRaw = json.optString("mood")
                            val expr = if (exprRaw.isNotBlank()) FacialExpression.fromId(exprRaw) else null
                            val mood = if (moodRaw.isNotBlank()) ConversationMood.fromId(moodRaw) else null
                            if (t.isNotBlank()) onEvent(LiveSocketEvent.OutputTranscript(t, expr, mood))
                        }
                        "interrupted" -> onEvent(LiveSocketEvent.Interrupted)
                        "turn_complete" -> onEvent(LiveSocketEvent.TurnComplete)
                        "error" -> onEvent(
                            LiveSocketEvent.Error(
                                json.optString("message", "Gemini Live error.")
                            )
                        )
                        "closed" -> onEvent(LiveSocketEvent.Closed)
                    }
                } catch (e: Exception) {
                    onEvent(LiveSocketEvent.Error(e.message ?: "Invalid live payload."))
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onEvent(LiveSocketEvent.Closed)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = when {
                    response != null -> "Live connection failed (HTTP ${response.code}). Check Backend URL in Settings."
                    else -> CompanionApiClient.friendlyConnectionError(normalizedHttp, t)
                }
                onEvent(LiveSocketEvent.Error(msg))
            }
        })
    }

    fun sendAudioChunk(base64Pcm: String) {
        val ws = webSocket ?: return
        val json = JSONObject()
            .put("type", "audio")
            .put("data", base64Pcm)
            .toString()
        ws.send(json)
    }

    fun sendScreenFrame(base64Jpeg: String) {
        val ws = webSocket ?: return
        val json = JSONObject()
            .put("type", "screen_frame")
            .put("data", base64Jpeg)
            .toString()
        ws.send(json)
    }

    fun sendPersonaUpdate(persona: String) {
        val ws = webSocket ?: return
        val json = JSONObject()
            .put("type", "update_persona")
            .put("persona", persona)
            .toString()
        ws.send(json)
    }

    fun disconnect() {
        try {
            webSocket?.close(1000, "User ended voice call")
        } catch (_: Exception) {
        }
        webSocket = null
    }

    private fun toWebSocketBase(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        return when {
            trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
            trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
            trimmed.startsWith("wss://") || trimmed.startsWith("ws://") -> trimmed
            else -> "ws://$trimmed"
        }
    }
}
