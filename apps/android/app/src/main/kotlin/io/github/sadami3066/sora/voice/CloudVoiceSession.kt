package io.github.sadami3066.sora.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import io.github.sadami3066.sora.data.CloudVoiceConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Голосовой ввод через облачное распознавание (по умолчанию Groq Whisper).
 * Нужен там, где в системе нет движка распознавания русского языка.
 */
/** Проверка ключа: возвращает HTTP-код ответа или null, если связи нет. */
internal fun probeCloudVoiceKey(config: CloudVoiceConfig): Int? {
    if (!config.usable) return null
    val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    val request = Request.Builder()
        .url(config.baseUrl.trimEnd('/') + "/models")
        .header("Authorization", "Bearer " + config.apiKey)
        .get()
        .build()
    return runCatching { client.newCall(request).execute().use { it.code } }.getOrNull()
}

internal class CloudVoiceSession(
    context: Context,
    private val config: CloudVoiceConfig,
) : VoiceSession {
    private val appContext = context.applicationContext
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var active: Active? = null

    override fun isAvailable(): Boolean = config.usable &&
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    override fun start(languageTag: String): Flow<SpeechEvent> = callbackFlow {
        if (!config.usable) {
            trySend(SpeechEvent.Failed(SpeechError.CONFIGURATION, 0))
            close()
            return@callbackFlow
        }
        val session = Active(this, languageTag)
        active?.release()
        active = session
        session.begin()
        awaitClose {
            if (active === session) active = null
            session.release()
        }
    }.buffer(Channel.UNLIMITED)

    override fun stop() {
        active?.requestStop()
    }

    override fun cancel() {
        active?.release()
        active = null
    }

    private inner class Active(
        private val events: SendChannel<SpeechEvent>,
        private val languageTag: String,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val stopped = AtomicBoolean(false)
        private val cancelled = AtomicBoolean(false)
        private val samples = ByteArrayOutputStream()
        private var record: AudioRecord? = null
        private var job: Job? = null

        fun begin() {
            job = scope.launch { recordLoop() }
        }

        fun requestStop() {
            stopped.set(true)
        }

        fun release() {
            cancelled.set(true)
            runCatching { record?.stop() }
            job?.cancel()
            scope.cancel()
        }

        @SuppressLint("MissingPermission")
        private suspend fun recordLoop() {
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) {
                fail(SpeechError.AUDIO)
                return
            }
            val bufferSize = maxOf(minBuffer, SAMPLE_RATE / 5 * 2)
            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            }.getOrNull()
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                fail(SpeechError.AUDIO)
                return
            }
            record = recorder
            val buffer = ByteArray(3200)
            try {
                recorder.startRecording()
                while (!cancelled.get() && !stopped.get()) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        samples.write(buffer, 0, read)
                        events.trySend(SpeechEvent.Volume(levelFor(buffer, read)))
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (_: Throwable) {
                runCatching { recorder.stop() }
                recorder.release()
                record = null
                fail(SpeechError.AUDIO)
                return
            }
            runCatching { recorder.stop() }
            recorder.release()
            record = null
            if (cancelled.get()) {
                events.close()
                return
            }
            val pcm = samples.toByteArray()
            if (pcm.size < SAMPLE_RATE / 2) {
                fail(SpeechError.NO_MATCH)
                return
            }
            val result = transcribe(wavBytes(pcm), languageTag)
            result.onSuccess { text ->
                val clean = text.trim()
                if (clean.isEmpty()) {
                    events.trySend(SpeechEvent.Failed(SpeechError.NO_MATCH, 0))
                } else {
                    events.trySend(SpeechEvent.Final(clean))
                }
            }.onFailure { error ->
                events.trySend(SpeechEvent.Failed(mapError(error), 0))
            }
            events.close()
        }

        private fun fail(error: SpeechError) {
            if (cancelled.get()) {
                events.close()
                return
            }
            events.trySend(SpeechEvent.Failed(error, 0))
            events.close()
        }
    }

    private fun transcribe(wav: ByteArray, languageTag: String): Result<String> = runCatching {
        try {
            requestTranscript(wav, languageTag, config.model)
        } catch (error: CloudHttpException) {
            // Провайдер мог переименовать модель: пробуем базовую.
            if (error.code == 400 || error.code == 404) {
                requestTranscript(wav, languageTag, FALLBACK_MODEL)
            } else {
                throw error
            }
        }
    }

    private fun requestTranscript(
        wav: ByteArray,
        languageTag: String,
        model: String,
    ): String {
        val url = config.baseUrl.trimEnd('/') + "/audio/transcriptions"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("language", languageCode(languageTag))
            .addFormDataPart("response_format", "json")
            .addFormDataPart("temperature", "0")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer " + config.apiKey)
            .post(body)
            .build()
        return http.newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw CloudHttpException(response.code, payload)
            }
            JSONObject(payload).optString("text").orEmpty()
        }
    }

    private fun languageCode(tag: String): String = tag.substringBefore('-').lowercase()

    private fun mapError(error: Throwable): SpeechError = when {
        error is CloudHttpException -> when (error.code) {
            401, 403 -> SpeechError.CONFIGURATION
            429 -> SpeechError.TOO_MANY_REQUESTS
            else -> SpeechError.SERVER
        }

        error is IOException -> SpeechError.NETWORK
        else -> SpeechError.UNKNOWN
    }

    private class CloudHttpException(val code: Int, message: String?) : IOException(message)

    private fun levelFor(buffer: ByteArray, length: Int): Float {
        var sum = 0.0
        var count = 0
        var index = 0
        while (index + 1 < length) {
            val sample = ((buffer[index].toInt() and 0xFF) or (buffer[index + 1].toInt() shl 8))
                .toShort() / 32768.0
            sum += sample * sample
            count += 1
            index += 2
        }
        if (count == 0) return 0.08f
        val rms = sqrt(sum / count)
        val db = 20.0 * log10(rms.coerceAtLeast(1e-7))
        return (((db + 2.0) / 12.0)).toFloat().coerceIn(0.08f, 1f)
    }

    private fun wavBytes(pcm: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        val byteRate = SAMPLE_RATE * 2
        fun int32(value: Int) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
            out.write((value shr 16) and 0xFF)
            out.write((value shr 24) and 0xFF)
        }

        fun int16(value: Int) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
        }

        out.write("RIFF".toByteArray())
        int32(36 + pcm.size)
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray())
        int32(16)
        int16(1)
        int16(1)
        int32(SAMPLE_RATE)
        int32(byteRate)
        int16(2)
        int16(16)
        out.write("data".toByteArray())
        int32(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    private companion object {
        const val SAMPLE_RATE = 16000
        const val FALLBACK_MODEL = "whisper-large-v3"
    }
}
