package io.github.sadami3066.sora.voice

import kotlinx.coroutines.flow.Flow

internal interface VoiceSession {
    fun isAvailable(): Boolean

    fun start(languageTag: String): Flow<SpeechEvent>

    fun stop()

    fun cancel()
}
