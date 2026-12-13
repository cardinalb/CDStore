// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import android.content.Context
import com.cdstore.app.data.repository.PreferencesGateway
import com.cdstore.app.util.PriceUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** User-selectable Material theme mode persisted in [AppPreferences]. */
enum class AppThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        /** Resolves a persisted enum name case-insensitively, defaulting to [SYSTEM]. */
        fun fromName(name: String?): AppThemeMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SYSTEM
    }
}

/**
 * Supported display currencies for purchase prices and portfolio valuations.
 *
 * @property code ISO 4217 currency code persisted in preferences.
 * @property symbol Short currency symbol used in compact UI fields.
 * @property displayLabel Combined symbol and code shown in currency pickers.
 * @property locale Locale used for number grouping and currency formatting.
 * @property decimalPlaces Fractional digit count (e.g., 0 for JPY, 2 for GBP/USD).
 */
enum class AppCurrency(
    val code: String,
    val symbol: String,
    val displayLabel: String,
    val locale: Locale,
    val decimalPlaces: Int = 2
) {
    GBP("GBP", "£", "£ GBP", Locale.UK, 2),
    USD("USD", "$", "$ USD", Locale.US, 2),
    EUR("EUR", "€", "€ EUR", Locale.GERMANY, 2),
    CAD("CAD", "CA$", "CA$ CAD", Locale.CANADA, 2),
    AUD("AUD", "A$", "A$ AUD", Locale("en", "AU"), 2),
    JPY("JPY", "¥", "¥ JPY", Locale.JAPAN, 0);

    companion object {
        /** Resolves a persisted ISO 4217 code case-insensitively, defaulting to [GBP]. */
        fun fromCode(code: String?): AppCurrency =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: GBP
    }
}

/** Immutable snapshot of UI appearance and currency preferences observed by the app shell. */
data class AppearanceSettings(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val compactList: Boolean = false,
    val currency: AppCurrency = AppCurrency.GBP
)

/** Latest outcome and timestamp (epoch ms) of a scheduled auto-backup run. */
data class AutoBackupStatusSnapshot(
    val status: String? = null,
    val epochMs: Long? = null
)

/**
 * Cadence for periodic background collection backups.
 *
 * @property intervalDays Repeat interval in days (`0` when disabled).
 */
enum class AutoBackupFrequency(val label: String, val intervalDays: Long) {
    OFF("Off", 0L),
    DAILY("Daily", 1L),
    WEEKLY("Weekly", 7L);

    companion object {
        /** Resolves a persisted frequency name case-insensitively, defaulting to [OFF]. */
        fun fromName(name: String?): AutoBackupFrequency =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OFF
    }
}

/**
 * Central SharedPreferences store for user settings, UI state, background job status, and the
 * Android Keystore-encrypted Discogs API token.
 *
 * Exposes reactive [StateFlow] snapshots for settings that drive Compose UI recomposition
 * ([appearanceSettings], [hasDiscogsToken], [lastAutoBackup], [lastEnrichmentStatus]), while
 * writing updates asynchronously via `SharedPreferences.Editor.apply()`.
 *
 * Sensitive token handling: the Discogs personal access token is stored encrypted under
 * `discogs_token_enc` via [TokenCipher]. Any legacy plaintext token stored under `discogs_token`
 * is transparently migrated to encrypted storage on first read (only removing the legacy key if
 * Keystore encryption succeeds).
 */
class AppPreferences(context: Context) : PreferencesGateway {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _appearanceSettings = MutableStateFlow(readAppearanceSettings())
    val appearanceSettings: StateFlow<AppearanceSettings> = _appearanceSettings.asStateFlow()

    private val _hasDiscogsToken = MutableStateFlow(readHasDiscogsTokenFlag())
    val hasDiscogsToken: StateFlow<Boolean> = _hasDiscogsToken.asStateFlow()

    private val _lastAutoBackup = MutableStateFlow(
        AutoBackupStatusSnapshot(
            status = getLastAutoBackupStatus(),
            epochMs = getLastAutoBackupEpochMs()
        )
    )
    val lastAutoBackup: StateFlow<AutoBackupStatusSnapshot> = _lastAutoBackup.asStateFlow()

    private val _lastEnrichmentStatus = MutableStateFlow(getLastEnrichmentStatus())
    val lastEnrichmentStatus: StateFlow<String?> = _lastEnrichmentStatus.asStateFlow()

    init {
        // Seed global price formatting before any screen renders currency strings.
        PriceUtils.setDefaultCurrency(_appearanceSettings.value.currency)
    }

    private fun readAppearanceSettings(): AppearanceSettings {
        return AppearanceSettings(
            themeMode = AppThemeMode.fromName(prefs.getString(KEY_THEME_MODE, AppThemeMode.SYSTEM.name)),
            dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, false),
            compactList = prefs.getBoolean(KEY_COMPACT_LIST, false),
            currency = AppCurrency.fromCode(prefs.getString(KEY_CURRENCY, AppCurrency.GBP.code))
        )
    }

    /**
     * Checks whether either an encrypted or legacy plaintext token entry exists without invoking
     * Keystore decryption during startup.
     */
    private fun readHasDiscogsTokenFlag(): Boolean {
        return !prefs.getString(KEY_DISCOGS_TOKEN_ENC, null).isNullOrBlank() ||
            !prefs.getString(KEY_DISCOGS_TOKEN, null).isNullOrBlank()
    }

    /** Persists the selected theme mode and emits an updated [appearanceSettings] snapshot. */
    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _appearanceSettings.value = _appearanceSettings.value.copy(themeMode = mode)
    }

    /** Toggles Material You dynamic color theming and updates [appearanceSettings]. */
    fun setDynamicColor(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
        _appearanceSettings.value = _appearanceSettings.value.copy(dynamicColor = enabled)
    }

    /** Toggles compact row density in list views and updates [appearanceSettings]. */
    fun setCompactList(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_COMPACT_LIST, enabled).apply()
        _appearanceSettings.value = _appearanceSettings.value.copy(compactList = enabled)
    }

    /** Persists the active display currency, updates [PriceUtils], and emits [appearanceSettings]. */
    fun setCurrency(currency: AppCurrency) {
        prefs.edit().putString(KEY_CURRENCY, currency.code).apply()
        PriceUtils.setDefaultCurrency(currency)
        _appearanceSettings.value = _appearanceSettings.value.copy(currency = currency)
    }

    override fun currentCurrency(): AppCurrency = _appearanceSettings.value.currency

    /**
     * Returns the decrypted Discogs personal access token, or an empty string if unset or
     * unreadable (for example, if the Android Keystore key was invalidated).
     *
     * If only a legacy plaintext entry exists, attempts to encrypt and migrate it in place before
     * returning the token.
     */
    override fun getDiscogsToken(): String {
        val encrypted = prefs.getString(KEY_DISCOGS_TOKEN_ENC, null)
        if (!encrypted.isNullOrBlank()) {
            return TokenCipher.decrypt(encrypted).orEmpty().trim()
        }
        // Transparently migrate any legacy plaintext token into encrypted storage
        val legacyPlaintext = prefs.getString(KEY_DISCOGS_TOKEN, "").orEmpty().trim()
        if (legacyPlaintext.isNotEmpty()) {
            // Only remove legacy plaintext if Keystore encryption succeeds
            val migrated = TokenCipher.encrypt(legacyPlaintext)
            if (migrated != null) {
                prefs.edit()
                    .putString(KEY_DISCOGS_TOKEN_ENC, migrated)
                    .remove(KEY_DISCOGS_TOKEN)
                    .apply()
                _hasDiscogsToken.value = true
            }
            return legacyPlaintext
        }
        return ""
    }

    /**
     * Encrypts and stores the Discogs token using Android Keystore via [TokenCipher], or clears
     * both encrypted and legacy plaintext entries when [token] is blank.
     *
     * @return `true` if the token was cleared or encrypted and persisted; `false` if Keystore
     *   encryption failed (leaving any previously stored token untouched).
     */
    fun setDiscogsToken(token: String): Boolean {
        val clean = token.trim()
        if (clean.isEmpty()) {
            prefs.edit()
                .remove(KEY_DISCOGS_TOKEN)
                .remove(KEY_DISCOGS_TOKEN_ENC)
                .apply()
            _hasDiscogsToken.value = false
            return true
        }
        val encrypted = TokenCipher.encrypt(clean) ?: return false
        prefs.edit()
            .putString(KEY_DISCOGS_TOKEN_ENC, encrypted)
            .remove(KEY_DISCOGS_TOKEN)
            .apply()
        _hasDiscogsToken.value = true
        return true
    }

    // --- Collection View & Sort Persistence ---
    fun isGridView(): Boolean = prefs.getBoolean(KEY_GRID_VIEW, false)

    fun setGridView(grid: Boolean) {
        prefs.edit().putBoolean(KEY_GRID_VIEW, grid).apply()
    }

    fun getSortOptionName(): String? = prefs.getString(KEY_SORT_OPTION, null)

    fun setSortOptionName(name: String) {
        prefs.edit().putString(KEY_SORT_OPTION, name).apply()
    }

    fun getGroupModeName(): String? = prefs.getString(KEY_GROUP_MODE, null)

    fun setGroupModeName(name: String) {
        prefs.edit().putString(KEY_GROUP_MODE, name).apply()
    }

    fun isScanBeepEnabled(): Boolean = prefs.getBoolean(KEY_SCAN_BEEP_ENABLED, true)

    fun setScanBeepEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SCAN_BEEP_ENABLED, enabled).apply()
    }

    // --- Auto-Backup Preferences ---
    fun getAutoBackupFrequency(): AutoBackupFrequency =
        AutoBackupFrequency.fromName(prefs.getString(KEY_AUTO_BACKUP_FREQ, AutoBackupFrequency.OFF.name))

    fun setAutoBackupFrequency(frequency: AutoBackupFrequency) {
        prefs.edit().putString(KEY_AUTO_BACKUP_FREQ, frequency.name).apply()
    }

    fun isAutoBackupWifiOnly(): Boolean = prefs.getBoolean(KEY_AUTO_BACKUP_WIFI_ONLY, true)

    fun setAutoBackupWifiOnly(wifiOnly: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_BACKUP_WIFI_ONLY, wifiOnly).apply()
    }

    /** Returns the epoch-ms timestamp of the most recent auto-backup, or `null` if never run. */
    fun getLastAutoBackupEpochMs(): Long? {
        // SharedPreferences has no nullable Long; -1L serves as the "never recorded" sentinel.
        val value = prefs.getLong(KEY_LAST_AUTO_BACKUP_MS, -1L)
        return if (value > 0L) value else null
    }

    /** Returns the status message from the last auto-backup run, or `null` if none recorded. */
    fun getLastAutoBackupStatus(): String? = prefs.getString(KEY_LAST_AUTO_BACKUP_STATUS, null)

    /** Persists the outcome of an auto-backup run and publishes it to [lastAutoBackup]. */
    fun recordAutoBackupResult(status: String, epochMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putLong(KEY_LAST_AUTO_BACKUP_MS, epochMs)
            .putString(KEY_LAST_AUTO_BACKUP_STATUS, status)
            .apply()
        _lastAutoBackup.value = AutoBackupStatusSnapshot(status = status, epochMs = epochMs)
    }

    // --- Loan Reminders ---
    fun isLoanReminderEnabled(): Boolean = prefs.getBoolean(KEY_LOAN_REMINDER_ENABLED, false)

    fun setLoanReminderEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOAN_REMINDER_ENABLED, enabled).apply()
    }

    /** Returns the overdue-loan threshold in days, clamped to the valid `7..365` range. */
    fun getLoanReminderDays(): Int = prefs.getInt(KEY_LOAN_REMINDER_DAYS, 30).coerceIn(7, 365)

    /** Persists the overdue-loan threshold in days, clamped to `7..365`. */
    fun setLoanReminderDays(days: Int) {
        prefs.edit().putInt(KEY_LOAN_REMINDER_DAYS, days.coerceIn(7, 365)).apply()
    }

    /** Digest of overdue loaned CDs from the last notification, used to suppress duplicate alerts. */
    fun getLastNotifiedLoanDigest(): String? = prefs.getString(KEY_LOAN_NOTIFIED_DIGEST, null)

    /** Epoch-ms timestamp when the last loan reminder notification was posted (`0` if never). */
    fun getLastLoanNotifiedEpochMs(): Long = prefs.getLong(KEY_LOAN_NOTIFIED_MS, 0L)

    /** Records the overdue-loan digest and timestamp after posting a reminder notification. */
    fun recordLoanNotification(digest: String, epochMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putString(KEY_LOAN_NOTIFIED_DIGEST, digest)
            .putLong(KEY_LOAN_NOTIFIED_MS, epochMs)
            .apply()
    }

    // --- Enrichment Status & Checkpoint ---
    /** Returns the summary status string from the latest batch metadata enrichment run. */
    fun getLastEnrichmentStatus(): String? = prefs.getString(KEY_LAST_ENRICHMENT_STATUS, null)

    /** Persists the latest enrichment summary string and publishes it to [lastEnrichmentStatus]. */
    fun recordEnrichmentStatus(status: String) {
        prefs.edit().putString(KEY_LAST_ENRICHMENT_STATUS, status).apply()
        _lastEnrichmentStatus.value = status
    }

    /** Returns the last processed CD row ID so interrupted batch enrichment can resume (`0` = start). */
    fun getEnrichmentCheckpointCdId(): Long = prefs.getLong(KEY_ENRICHMENT_CHECKPOINT_ID, 0L)

    /** Saves the resume checkpoint CD row ID for background batch enrichment (`0` resets). */
    fun setEnrichmentCheckpointCdId(cdId: Long) {
        prefs.edit().putLong(KEY_ENRICHMENT_CHECKPOINT_ID, cdId).apply()
    }

    companion object {
        private const val PREFS_NAME = "cdstore_settings"
        private const val KEY_DISCOGS_TOKEN = "discogs_token"
        private const val KEY_DISCOGS_TOKEN_ENC = "discogs_token_enc"
        private const val KEY_AUTO_BACKUP_FREQ = "auto_backup_freq"
        private const val KEY_AUTO_BACKUP_WIFI_ONLY = "auto_backup_wifi_only"
        private const val KEY_LAST_AUTO_BACKUP_MS = "last_auto_backup_ms"
        private const val KEY_LAST_AUTO_BACKUP_STATUS = "last_auto_backup_status"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_COMPACT_LIST = "compact_list"
        private const val KEY_CURRENCY = "currency"
        private const val KEY_GRID_VIEW = "grid_view"
        private const val KEY_SORT_OPTION = "sort_option"
        private const val KEY_GROUP_MODE = "group_mode"
        private const val KEY_SCAN_BEEP_ENABLED = "scan_beep_enabled"
        private const val KEY_LOAN_REMINDER_ENABLED = "loan_reminder_enabled"
        private const val KEY_LOAN_REMINDER_DAYS = "loan_reminder_days"
        private const val KEY_LOAN_NOTIFIED_DIGEST = "loan_notified_digest"
        private const val KEY_LOAN_NOTIFIED_MS = "loan_notified_ms"
        private const val KEY_LAST_ENRICHMENT_STATUS = "last_enrichment_status"
        private const val KEY_ENRICHMENT_CHECKPOINT_ID = "enrichment_checkpoint_id"
    }
}
