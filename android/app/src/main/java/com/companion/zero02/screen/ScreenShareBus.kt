package com.companion.zero02.screen

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

object ScreenShareBus {
    private val _isSharing = MutableStateFlow(false)
    val isSharing: StateFlow<Boolean> = _isSharing.asStateFlow()

    private val _latestFrameBase64 = MutableStateFlow<String?>(null)
    val latestFrameBase64: StateFlow<String?> = _latestFrameBase64.asStateFlow()

    private val _frames = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val frames: SharedFlow<String> = _frames.asSharedFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val errors: SharedFlow<String> = _errors.asSharedFlow()

    fun setSharing(active: Boolean) {
        _isSharing.value = active
        if (!active) {
            _latestFrameBase64.value = null
        }
    }

    fun emitFrame(base64Jpeg: String) {
        _latestFrameBase64.value = base64Jpeg
        _frames.tryEmit(base64Jpeg)
    }

    fun emitError(message: String) {
        _errors.tryEmit(message)
    }
}
