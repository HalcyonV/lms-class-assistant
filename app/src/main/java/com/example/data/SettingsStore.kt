package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.AppSettings
import com.example.domain.CalendarParserConfig
import com.example.domain.ChatMessageMode
import com.example.domain.FarewellSettings
import com.example.domain.GreetingSettings
import com.example.domain.LmsUrlPolicy
import com.example.domain.OperationMode
import com.example.domain.QuickCommentsDefaults
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "lms_settings")

class SettingsStore(private val context: Context) {

    private object Keys {
        val OPERATION_MODE = stringPreferencesKey("operation_mode")
        val AUTO_JOIN = booleanPreferencesKey("auto_join_enabled")
        val GREETING = booleanPreferencesKey("greeting_enabled")
        val JOIN_AUDIO = booleanPreferencesKey("join_audio_enabled")
        val EXTRA_BBB_HOST = stringPreferencesKey("extra_bbb_host")
        val SEL_ROW = stringPreferencesKey("parser_row_selector")
        val SEL_TITLE = stringPreferencesKey("parser_title_selector")
        val SEL_LINK = stringPreferencesKey("parser_link_selector")
        val SEL_DATE = stringPreferencesKey("parser_date_selector")
        val QUICK_COMMENTS = stringPreferencesKey("quick_comments")
        val CONFIRM_QUICK_COMMENT = booleanPreferencesKey("confirm_before_quick_comment")
        val LAST_SYNC = longPreferencesKey("last_sync_millis")
        val SERVER_CLOCK_OFFSET = longPreferencesKey("server_clock_offset_millis")
        val SERVER_CLOCK_SYNCED = booleanPreferencesKey("server_clock_synced")
        val DISMISSED_UPDATE_VERSION_CODE = intPreferencesKey("dismissed_update_version_code")
        val GREETING_MODE = stringPreferencesKey("greeting_mode")
        val GREETING_TEXT = stringPreferencesKey("greeting_message_text")
        val GREETING_AUTO_WINDOW_MINUTES = intPreferencesKey("greeting_auto_window_minutes")
        val GREETING_LATE_MODE = stringPreferencesKey("greeting_late_mode")
        val FAREWELL_MODE = stringPreferencesKey("farewell_mode")
        val FAREWELL_TEXT = stringPreferencesKey("farewell_message_text")
        val FAREWELL_REQUIRED_SENDERS = intPreferencesKey("farewell_required_distinct_senders")
        val FAREWELL_WINDOW_SECONDS = intPreferencesKey("farewell_window_seconds")
    }

    private val defaults = CalendarParserConfig()

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val rawAutoJoin = prefs[Keys.AUTO_JOIN] ?: true
        val savedMode = prefs[Keys.OPERATION_MODE]
        val mode = when (savedMode) {
            OperationMode.FULL_AUTO.name -> OperationMode.FULL_AUTO
            OperationMode.MANUAL_AUTO_CHAT.name -> OperationMode.MANUAL_AUTO_CHAT
            else -> if (rawAutoJoin) OperationMode.FULL_AUTO else OperationMode.MANUAL_AUTO_CHAT
        }
        val legacyGreetingEnabled = prefs[Keys.GREETING] ?: true
        val greetingMode = parseChatMessageMode(
            raw = prefs[Keys.GREETING_MODE],
            fallback = if (legacyGreetingEnabled) ChatMessageMode.AUTO else ChatMessageMode.OFF
        )
        val greetingLateMode = parseChatMessageMode(
            raw = prefs[Keys.GREETING_LATE_MODE],
            fallback = ChatMessageMode.CONFIRM
        )
        val greetingText = prefs[Keys.GREETING_TEXT]
            ?.takeIf { it.isNotBlank() }
            ?: GreetingSettings.DEFAULT_GREETING_TEXT
        val greetingAutoWindow = (prefs[Keys.GREETING_AUTO_WINDOW_MINUTES]
            ?: GreetingSettings.DEFAULT_AUTO_WINDOW_MINUTES)
            .coerceIn(0, GreetingSettings.MAX_AUTO_WINDOW_MINUTES)

        val farewellSettings = resolveFarewellSettings(
            rawMode = prefs[Keys.FAREWELL_MODE],
            rawText = prefs[Keys.FAREWELL_TEXT],
            rawRequiredSenders = prefs[Keys.FAREWELL_REQUIRED_SENDERS],
            rawWindowSeconds = prefs[Keys.FAREWELL_WINDOW_SECONDS],
            legacyGreetingEnabled = legacyGreetingEnabled
        )

        AppSettings(
            operationMode = mode,
            autoJoinEnabled = mode == OperationMode.FULL_AUTO && rawAutoJoin,
            greetingEnabled = legacyGreetingEnabled,
            joinAudioEnabled = prefs[Keys.JOIN_AUDIO] ?: true,
            extraBbbHost = prefs[Keys.EXTRA_BBB_HOST].orEmpty(),
            parserConfig = CalendarParserConfig(
                eventRowSelector = prefs[Keys.SEL_ROW]?.takeIf { it.isNotBlank() } ?: defaults.eventRowSelector,
                titleSelector = prefs[Keys.SEL_TITLE]?.takeIf { it.isNotBlank() } ?: defaults.titleSelector,
                linkSelector = prefs[Keys.SEL_LINK]?.takeIf { it.isNotBlank() } ?: defaults.linkSelector,
                dateSelector = prefs[Keys.SEL_DATE]?.takeIf { it.isNotBlank() } ?: defaults.dateSelector
            ),
            quickComments = QuickCommentsDefaults.decode(prefs[Keys.QUICK_COMMENTS]),
            confirmBeforeQuickComment = prefs[Keys.CONFIRM_QUICK_COMMENT] ?: true,
            lastSyncMillis = prefs[Keys.LAST_SYNC] ?: 0L,
            greetingSettings = GreetingSettings(
                mode = greetingMode,
                messageText = greetingText,
                autoWindowMinutes = greetingAutoWindow,
                lateMode = greetingLateMode
            ),
            farewellSettings = farewellSettings
        )
    }

    internal fun resolveFarewellSettings(
        rawMode: String?,
        rawText: String?,
        rawRequiredSenders: Int?,
        rawWindowSeconds: Int?,
        legacyGreetingEnabled: Boolean
    ): FarewellSettings {
        val fallbackMode = if (legacyGreetingEnabled) ChatMessageMode.AUTO else ChatMessageMode.OFF
        return FarewellSettings(
            mode = parseChatMessageMode(raw = rawMode, fallback = fallbackMode),
            messageText = rawText?.takeIf { it.isNotBlank() } ?: FarewellSettings.DEFAULT_FAREWELL_TEXT,
            requiredDistinctSenders = (rawRequiredSenders ?: FarewellSettings.DEFAULT_REQUIRED_DISTINCT_SENDERS)
                .coerceIn(FarewellSettings.MIN_DISTINCT_SENDERS, FarewellSettings.MAX_DISTINCT_SENDERS),
            windowSeconds = (rawWindowSeconds ?: FarewellSettings.DEFAULT_WINDOW_SECONDS)
                .coerceIn(FarewellSettings.MIN_WINDOW_SECONDS, FarewellSettings.MAX_WINDOW_SECONDS)
        )
    }

    private fun parseChatMessageMode(raw: String?, fallback: ChatMessageMode): ChatMessageMode {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { ChatMessageMode.valueOf(raw) }.getOrDefault(fallback)
    }

    suspend fun getCurrent(): AppSettings = settingsFlow.first()

    suspend fun setOperationMode(mode: OperationMode) {
        context.settingsDataStore.edit {
            it[Keys.OPERATION_MODE] = mode.name
            it[Keys.AUTO_JOIN] = (mode == OperationMode.FULL_AUTO)
        }
    }

    suspend fun setAutoJoin(enabled: Boolean) {
        context.settingsDataStore.edit {
            it[Keys.AUTO_JOIN] = enabled
            it[Keys.OPERATION_MODE] = if (enabled) OperationMode.FULL_AUTO.name else OperationMode.MANUAL_AUTO_CHAT.name
        }
    }

    suspend fun setGreetingEnabled(enabled: Boolean) {
        context.settingsDataStore.edit {
            it[Keys.GREETING] = enabled
            it[Keys.GREETING_MODE] = if (enabled) ChatMessageMode.AUTO.name else ChatMessageMode.OFF.name
        }
    }

    suspend fun setGreetingMode(mode: ChatMessageMode) {
        context.settingsDataStore.edit {
            it[Keys.GREETING_MODE] = mode.name
            it[Keys.GREETING] = (mode != ChatMessageMode.OFF)
        }
    }

    suspend fun setGreetingMessageText(text: String) {
        val cleaned = text.trim().ifEmpty { GreetingSettings.DEFAULT_GREETING_TEXT }
        context.settingsDataStore.edit { it[Keys.GREETING_TEXT] = cleaned }
    }

    suspend fun setGreetingAutoWindowMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(0, GreetingSettings.MAX_AUTO_WINDOW_MINUTES)
        context.settingsDataStore.edit { it[Keys.GREETING_AUTO_WINDOW_MINUTES] = clamped }
    }

    suspend fun setGreetingLateMode(mode: ChatMessageMode) {
        context.settingsDataStore.edit { it[Keys.GREETING_LATE_MODE] = mode.name }
    }

    suspend fun setGreetingSettings(settings: GreetingSettings) {
        context.settingsDataStore.edit {
            it[Keys.GREETING_MODE] = settings.mode.name
            it[Keys.GREETING] = (settings.mode != ChatMessageMode.OFF)
            it[Keys.GREETING_TEXT] = settings.sanitizedMessageText
            it[Keys.GREETING_AUTO_WINDOW_MINUTES] = settings.sanitizedAutoWindowMinutes
            it[Keys.GREETING_LATE_MODE] = settings.lateMode.name
        }
    }

    suspend fun setFarewellMode(mode: ChatMessageMode) {
        context.settingsDataStore.edit { it[Keys.FAREWELL_MODE] = mode.name }
    }

    suspend fun setFarewellMessageText(text: String) {
        val cleaned = text.trim().ifEmpty { FarewellSettings.DEFAULT_FAREWELL_TEXT }
        context.settingsDataStore.edit { it[Keys.FAREWELL_TEXT] = cleaned }
    }

    suspend fun setFarewellRequiredDistinctSenders(count: Int) {
        val clamped = count.coerceIn(FarewellSettings.MIN_DISTINCT_SENDERS, FarewellSettings.MAX_DISTINCT_SENDERS)
        context.settingsDataStore.edit { it[Keys.FAREWELL_REQUIRED_SENDERS] = clamped }
    }

    suspend fun setFarewellWindowSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(FarewellSettings.MIN_WINDOW_SECONDS, FarewellSettings.MAX_WINDOW_SECONDS)
        context.settingsDataStore.edit { it[Keys.FAREWELL_WINDOW_SECONDS] = clamped }
    }

    suspend fun setFarewellSettings(settings: FarewellSettings) {
        context.settingsDataStore.edit {
            it[Keys.FAREWELL_MODE] = settings.mode.name
            it[Keys.FAREWELL_TEXT] = settings.sanitizedMessageText
            it[Keys.FAREWELL_REQUIRED_SENDERS] = settings.sanitizedRequiredDistinctSenders
            it[Keys.FAREWELL_WINDOW_SECONDS] = settings.sanitizedWindowSeconds
        }
    }

    suspend fun setJoinAudioEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.JOIN_AUDIO] = enabled }
    }

    suspend fun updateParserConfig(config: CalendarParserConfig, extraBbbHost: String) {
        val safeHost = LmsUrlPolicy.normalizeAllowedHost(extraBbbHost)
        context.settingsDataStore.edit {
            it[Keys.SEL_ROW] = config.eventRowSelector.trim().ifBlank { defaults.eventRowSelector }
            it[Keys.SEL_TITLE] = config.titleSelector.trim().ifBlank { defaults.titleSelector }
            it[Keys.SEL_LINK] = config.linkSelector.trim().ifBlank { defaults.linkSelector }
            it[Keys.SEL_DATE] = config.dateSelector.trim().ifBlank { defaults.dateSelector }
            it[Keys.EXTRA_BBB_HOST] = safeHost
        }
    }

    suspend fun setLastSyncMillis(millis: Long) {
        context.settingsDataStore.edit { it[Keys.LAST_SYNC] = millis }
    }

    suspend fun saveQuickComments(comments: List<String>) {
        val encoded = QuickCommentsDefaults.encode(comments)
        context.settingsDataStore.edit {
            it[Keys.QUICK_COMMENTS] = encoded
        }
    }

    suspend fun resetQuickComments() {
        context.settingsDataStore.edit {
            it.remove(Keys.QUICK_COMMENTS)
        }
    }

    suspend fun setConfirmBeforeQuickComment(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.CONFIRM_QUICK_COMMENT] = enabled }
    }

    suspend fun resetLastSync() {
        context.settingsDataStore.edit { it[Keys.LAST_SYNC] = 0L }
    }

    suspend fun saveServerClockOffsetMillis(offsetMillis: Long) {
        context.settingsDataStore.edit {
            it[Keys.SERVER_CLOCK_OFFSET] = offsetMillis
            it[Keys.SERVER_CLOCK_SYNCED] = true
        }
    }

    suspend fun loadServerClockOffset(): Pair<Long, Boolean> {
        val prefs = context.settingsDataStore.data.first()
        val synced = prefs[Keys.SERVER_CLOCK_SYNCED] ?: false
        val offset = if (synced) (prefs[Keys.SERVER_CLOCK_OFFSET] ?: 0L) else 0L
        return offset to synced
    }

    suspend fun clearServerClockOffset() {
        context.settingsDataStore.edit {
            it[Keys.SERVER_CLOCK_OFFSET] = 0L
            it[Keys.SERVER_CLOCK_SYNCED] = false
        }
    }

    val dismissedUpdateVersionCodeFlow: Flow<Int> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.DISMISSED_UPDATE_VERSION_CODE] ?: 0
    }

    suspend fun getDismissedUpdateVersionCode(): Int = dismissedUpdateVersionCodeFlow.first()

    suspend fun setDismissedUpdateVersionCode(versionCode: Int) {
        context.settingsDataStore.edit {
            it[Keys.DISMISSED_UPDATE_VERSION_CODE] = versionCode.coerceAtLeast(0)
        }
    }
}
