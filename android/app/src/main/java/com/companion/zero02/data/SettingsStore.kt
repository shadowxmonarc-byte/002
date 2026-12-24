package com.companion.zero02.data

import android.content.Context
import com.companion.zero02.network.CompanionApiClient

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("zero02_prefs", Context.MODE_PRIVATE)

    fun load(): CompanionSettings {
        val qualityName = prefs.getString(KEY_QUALITY, RenderQualityPreset.MID_RANGE_BALANCED.name)
        val quality = RenderQualityPreset.entries.firstOrNull { it.name == qualityName }
            ?: RenderQualityPreset.MID_RANGE_BALANCED
        val defaultUrl = CompanionApiClient.defaultBackendUrl()
        val storedUrl = prefs.getString(KEY_BACKEND_URL, null)?.trim()

        return CompanionSettings(
            backendUrl = if (storedUrl.isNullOrEmpty()) defaultUrl else storedUrl,
            selectedVoice = prefs.getString(KEY_VOICE, "Zephyr") ?: "Zephyr",
            personaInstruction = prefs.getString(KEY_PERSONA, "") ?: "",
            qualityPreset = quality,
            idleAnimationIndex = prefs.getInt(KEY_IDLE_ANIM, 0),
            speakingReactionAnimationIndex = prefs.getInt(KEY_SPEAK_ANIM, 1)
        )
    }

    fun save(settings: CompanionSettings) {
        prefs.edit()
            .putString(KEY_BACKEND_URL, settings.backendUrl.trim().trimEnd('/'))
            .putString(KEY_VOICE, settings.selectedVoice)
            .putString(KEY_PERSONA, settings.personaInstruction)
            .putString(KEY_QUALITY, settings.qualityPreset.name)
            .putInt(KEY_IDLE_ANIM, settings.idleAnimationIndex)
            .putInt(KEY_SPEAK_ANIM, settings.speakingReactionAnimationIndex)
            .apply()
    }

    fun loadCustomGlbUri(): String? = prefs.getString(KEY_CUSTOM_GLB_URI, null)

    fun saveCustomGlbUri(uri: String?) {
        prefs.edit().apply {
            if (uri == null) remove(KEY_CUSTOM_GLB_URI) else putString(KEY_CUSTOM_GLB_URI, uri)
        }.apply()
    }

    companion object {
        private const val KEY_BACKEND_URL = "backend_url"
        private const val KEY_VOICE = "selected_voice"
        private const val KEY_PERSONA = "persona_instruction"
        private const val KEY_QUALITY = "quality_preset"
        private const val KEY_IDLE_ANIM = "idle_anim_index"
        private const val KEY_SPEAK_ANIM = "speak_anim_index"
        private const val KEY_CUSTOM_GLB_URI = "custom_glb_uri"
    }
}
