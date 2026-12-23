package com.companion.zero02.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class VoiceAudioEngine(
    private val scope: CoroutineScope,
    private val onMicPcmChunk: (base64Pcm: String, rms: Float) -> Unit
) {
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var recordJob: Job? = null

    private var audioTrack: AudioTrack? = null
    private var playbackJob: Job? = null
    private var playbackQueue: Channel<ByteArray>? = null
    private val trackLock = Any()
    private val isInterrupting = AtomicBoolean(false)

    @Volatile
    var isMuted: Boolean = false

    @SuppressLint("MissingPermission")
    fun startCapture() {
        if (recordJob?.isActive == true) return

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("Unable to initialize microphone AudioRecord.")
        }

        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                enabled = true
            }
        }

        audioRecord = record
        record.startRecording()

        recordJob = scope.launch(Dispatchers.IO) {
            val chunkBytes = 1280 // 40ms @ 16kHz PCM16 mono
            val buffer = ByteArray(chunkBytes)
            while (isActive) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0 && !isMuted) {
                    val rms = computePcm16Rms(buffer, read)
                    val encoded = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                    onMicPcmChunk(encoded, rms)
                }
            }
        }
    }

    fun startPlayback() {
        synchronized(trackLock) {
            if (audioTrack != null && playbackJob?.isActive == true) return
            val sampleRate = 24000
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4800)

            val track = audioTrack ?: AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setSessionId(AudioManager.AUDIO_SESSION_ID_GENERATE)
                .build()
                .also { it.play() }

            audioTrack = track
            isInterrupting.set(false)

            val queue = Channel<ByteArray>(Channel.UNLIMITED)
            playbackQueue?.close()
            playbackQueue = queue
            playbackJob?.cancel()
            playbackJob = scope.launch(Dispatchers.IO) {
                for (chunk in queue) {
                    if (!isActive) break
                    if (isInterrupting.get()) continue
                    val activeTrack = synchronized(trackLock) { audioTrack } ?: break
                    try {
                        if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            activeTrack.play()
                        }
                        activeTrack.write(chunk, 0, chunk.size)
                    } catch (_: IllegalStateException) {
                        // Track stopped/reclaimed concurrently
                    }
                }
            }
        }
    }

    fun enqueuePlaybackBase64(base64Pcm: String) {
        val bytes = try {
            Base64.decode(base64Pcm, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            return
        }
        if (bytes.isEmpty()) return
        isInterrupting.set(false)
        playbackQueue?.trySend(bytes)
    }

    fun interruptPlayback() {
        isInterrupting.set(true)
        val queue = playbackQueue
        if (queue != null) {
            while (queue.tryReceive().isSuccess) {
                // Drain queued chunks non-blockingly
            }
        }
        synchronized(trackLock) {
            val track = audioTrack ?: return
            try {
                track.pause()
                track.flush()
                track.play()
            } catch (_: IllegalStateException) {
                // Ignore if track is releasing
            }
        }
    }

    fun stopAll() {
        recordJob?.cancel()
        recordJob = null

        isInterrupting.set(true)
        playbackQueue?.close()
        playbackQueue = null
        playbackJob?.cancel()
        playbackJob = null

        try {
            echoCanceler?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null

        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null

        synchronized(trackLock) {
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.stop()
            } catch (_: Exception) {
            }
            try {
                audioTrack?.release()
            } catch (_: Exception) {
            }
            audioTrack = null
        }
    }

    private fun computePcm16Rms(bytes: ByteArray, length: Int): Float {
        val samples = length / 2
        if (samples <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until samples) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSq += sample * sample
        }
        return (sqrt(sumSq / samples) * 3.0).toFloat().coerceIn(0f, 1f)
    }
}
