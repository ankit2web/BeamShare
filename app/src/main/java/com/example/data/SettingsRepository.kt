package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.chat.ChatSkin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.net.URI
import java.security.SecureRandom

private val Context.beamDropDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "beamdrop_settings"
)

data class SignalingSettings(
    val topicSecret: String = SettingsRepository.DEFAULT_TOPIC_SECRET,
    val ntfyServerUrl: String = SettingsRepository.DEFAULT_NTFY_SERVER_URL
)

class SettingsRepository(private val context: Context) {

    companion object {
        const val DEFAULT_TOPIC_SECRET = "beamdrop-public"
        const val DEFAULT_NTFY_SERVER_URL = "https://ntfy.sh"

        private val KEY_TOPIC_SECRET = stringPreferencesKey("topic_secret")
        private val KEY_NTFY_SERVER_URL = stringPreferencesKey("ntfy_server_url")
        private val KEY_CHAT_SKIN = stringPreferencesKey("chat_skin")
        private val KEY_CLEAR_CHAT_ON_DISCONNECT = booleanPreferencesKey("clear_chat_on_disconnect")
        private const val SECRET_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
    }

    private val secureRandom = SecureRandom()

    val settingsFlow: Flow<SignalingSettings> = context.beamDropDataStore.data.map { prefs ->
        val savedSecret = prefs[KEY_TOPIC_SECRET]?.trim().orEmpty()
        val savedUrl = prefs[KEY_NTFY_SERVER_URL]?.trim().orEmpty()
        SignalingSettings(
            topicSecret = savedSecret.ifBlank { DEFAULT_TOPIC_SECRET },
            ntfyServerUrl = normalizeServerUrlOrDefault(savedUrl)
        )
    }

    val chatSkinFlow: Flow<ChatSkin> = context.beamDropDataStore.data.map { prefs ->
        ChatSkin.fromStorageKey(prefs[KEY_CHAT_SKIN])
    }

    val clearChatOnDisconnectFlow: Flow<Boolean> = context.beamDropDataStore.data.map { prefs ->
        prefs[KEY_CLEAR_CHAT_ON_DISCONNECT] ?: true
    }

    suspend fun saveChatSkin(skin: ChatSkin) {
        context.beamDropDataStore.edit { prefs ->
            prefs[KEY_CHAT_SKIN] = skin.name
        }
    }

    suspend fun saveClearChatOnDisconnect(clearOnDisconnect: Boolean) {
        context.beamDropDataStore.edit { prefs ->
            prefs[KEY_CLEAR_CHAT_ON_DISCONNECT] = clearOnDisconnect
        }
    }

    suspend fun saveSettings(topicSecret: String, ntfyServerUrl: String): Result<SignalingSettings> {
        val cleanedSecret = topicSecret.trim().ifBlank { DEFAULT_TOPIC_SECRET }
        val normalizedUrl = validateAndNormalizeServerUrl(ntfyServerUrl)
            ?: return Result.failure(IllegalArgumentException("Enter a valid https:// or http:// ntfy server URL"))

        context.beamDropDataStore.edit { prefs ->
            prefs[KEY_TOPIC_SECRET] = cleanedSecret
            prefs[KEY_NTFY_SERVER_URL] = normalizedUrl
        }
        return Result.success(SignalingSettings(cleanedSecret, normalizedUrl))
    }

    fun generateRandomSecret(): String {
        fun group(len: Int): String = buildString(len) {
            repeat(len) {
                append(SECRET_ALPHABET[secureRandom.nextInt(SECRET_ALPHABET.length)])
            }
        }
        return "bd-${group(4)}-${group(4)}-${group(4)}"
    }

    fun validateAndNormalizeServerUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_NTFY_SERVER_URL
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            if ((scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()) {
                trimmed
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeServerUrlOrDefault(raw: String): String {
        return validateAndNormalizeServerUrl(raw) ?: DEFAULT_NTFY_SERVER_URL
    }
}
