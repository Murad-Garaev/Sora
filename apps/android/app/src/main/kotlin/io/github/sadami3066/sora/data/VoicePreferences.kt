package io.github.sadami3066.sora.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.voiceStore by preferencesDataStore(name = "voice")

const val CLOUD_VOICE_DEFAULT_BASE_URL = "https://api.groq.com/openai/v1"
const val CLOUD_VOICE_DEFAULT_MODEL = "whisper-large-v3-turbo"

data class CloudVoiceConfig(
    val baseUrl: String = CLOUD_VOICE_DEFAULT_BASE_URL,
    val model: String = CLOUD_VOICE_DEFAULT_MODEL,
    val apiKey: String = "",
) {
    val usable: Boolean
        get() = apiKey.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank()
}

class VoicePreferences(context: Context) {
    private val store = context.applicationContext.voiceStore
    private val autoSpeakKey = booleanPreferencesKey("auto_speak")
    private val cloudEnabledKey = booleanPreferencesKey("cloud_enabled")
    private val cloudApiKeyKey = stringPreferencesKey("cloud_api_key")
    private val cloudBaseUrlKey = stringPreferencesKey("cloud_base_url")
    private val cloudModelKey = stringPreferencesKey("cloud_model")

    val autoSpeak: Flow<Boolean> = store.data
        .map { values -> values[autoSpeakKey] ?: false }
        .catch { error -> if (error is IOException) emit(false) else throw error }

    val cloudConfig: Flow<CloudVoiceConfig> = store.data
        .map { values ->
            CloudVoiceConfig(
                baseUrl = values[cloudBaseUrlKey]?.takeIf { it.isNotBlank() } ?: CLOUD_VOICE_DEFAULT_BASE_URL,
                model = values[cloudModelKey]?.takeIf { it.isNotBlank() } ?: CLOUD_VOICE_DEFAULT_MODEL,
                apiKey = values[cloudApiKeyKey].orEmpty(),
            )
        }
        .catch { error -> if (error is IOException) emit(CloudVoiceConfig()) else throw error }

    val cloudEnabled: Flow<Boolean> = store.data
        .map { values -> values[cloudEnabledKey] ?: false }
        .catch { error -> if (error is IOException) emit(false) else throw error }

    suspend fun setAutoSpeak(enabled: Boolean) {
        store.edit { it[autoSpeakKey] = enabled }
    }

    suspend fun setCloudEnabled(enabled: Boolean) {
        store.edit { it[cloudEnabledKey] = enabled }
    }

    suspend fun setCloudApiKey(key: String) {
        store.edit { it[cloudApiKeyKey] = key.trim() }
    }

    suspend fun setCloudBaseUrl(url: String) {
        val value = url.trim().ifBlank { CLOUD_VOICE_DEFAULT_BASE_URL }
        store.edit { it[cloudBaseUrlKey] = value }
    }

    suspend fun setCloudModel(model: String) {
        val value = model.trim().ifBlank { CLOUD_VOICE_DEFAULT_MODEL }
        store.edit { it[cloudModelKey] = value }
    }
}
