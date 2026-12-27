package io.github.sadami3066.sora.voice

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import io.github.sadami3066.sora.assistant.AssistantOverlayActivity

/**
 * Сессия голосового ассистента: система открывает её при вызове ассистента.
 * Сразу передаём управление оверлею Sora и закрываемся, чтобы не мешать.
 */
class SoraVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        SoraVoiceSession(this)
}

private class SoraVoiceSession(
    service: VoiceInteractionSessionService,
) : VoiceInteractionSession(service) {
    override fun onCreate(args: Bundle?) {
        super.onCreate(args)
        val intent = Intent(context, AssistantOverlayActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
        finish()
    }
}
