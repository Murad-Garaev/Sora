package io.github.sadami3066.sora.voice

import android.service.voice.VoiceInteractionService

/**
 * Системный голосовой ассистент.
 *
 * Регистрирует Sora в слоте voice_interaction_service, чтобы прошивка
 * видела приложение как ассистента, а не только как обработчик ASSIST.
 * Сама работа с UI идёт через [io.github.sadami3066.sora.assistant.AssistantOverlayActivity].
 */
class SoraVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() = Unit

    override fun onShutdown() = Unit
}
