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

enum class AppThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromName(name: String?): AppThemeMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SYSTEM
    }
}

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
        fun fromCode(code: String?): AppCurrency =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: GBP
    }
}

data class AppearanceSettings(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val compactList: Boolean = false,
    val currency: AppCurrency = AppCurrency.GBP
)

data class AutoBackupStatusSnapshot(
    val status: String? = null,
    val epochMs: Long? = null
)

enum class AutoBackupFrequency(val label: String, val intervalDays: Long) {
    OFF("Off", 0L),
    DAILY("Daily", 1L),
    WEEKLY("Weekly", 7L);

    companion object {
        fun fromName(name: String?): AutoBackupFrequency =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OFF
    }
}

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

    private fun readHasDiscogsTokenFlag(): Boolean {
        return !prefs.getString(KEY_DISCOGS_TOKEN_ENC, null).isNullOrBlank() ||
            !prefs.getString(KEY_DISCOGS_TOKEN, null).isNullOrBlank()
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _appearanceSettings.value = _appearanceSettings.value.copy(themeMode = mode)
    }

    fun setDynamicColor(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
        _appearanceSettings.value = _appearanceSettings.value.copy(dynamicColor = enabled)
    }

    fun setCompactList(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_COMPACT_LIST, enabled).apply()
        _appearanceSettings.value = _appearanceSettings.value.copy(compactList = enabled)
    }

    fun setCurrency(currency: AppCurrency) {
        prefs.edit().putString(KEY_CURRENCY, currency.code).apply()
        PriceUtils.setDefaultCurrency(currency)
        _appearanceSettings.value = _appearanceSettings.value.copy(currency = currency)
    }

    override fun currentCurrency(): AppCurrency = _appearanceSettings.value.currency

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
     * Encrypts and stores the Discogs token in Android Keystore.
     * Returns false (preserving any previously stored token untouched) if Keystore encryption fails.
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

    fun getLastAutoBackupEpochMs(): Long? {
        val value = prefs.getLong(KEY_LAST_AUTO_BACKUP_MS, -1L)
        return if (value > 0L) value else null
    }

    fun getLastAutoBackupStatus(): String? = prefs.getString(KEY_LAST_AUTO_BACKUP_STATUS, null)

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

    fun getLoanReminderDays(): Int = prefs.getInt(KEY_LOAN_REMINDER_DAYS, 30).coerceIn(7, 365)

    fun setLoanReminderDays(days: Int) {
        prefs.edit().putInt(KEY_LOAN_REMINDER_DAYS, days.coerceIn(7, 365)).apply()
    }

    fun getLastNotifiedLoanDigest(): String? = prefs.getString(KEY_LOAN_NOTIFIED_DIGEST, null)

    fun getLastLoanNotifiedEpochMs(): Long = prefs.getLong(KEY_LOAN_NOTIFIED_MS, 0L)

    fun recordLoanNotification(digest: String, epochMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putString(KEY_LOAN_NOTIFIED_DIGEST, digest)
            .putLong(KEY_LOAN_NOTIFIED_MS, epochMs)
            .apply()
    }

    // --- Enrichment Status & Checkpoint ---
    fun getLastEnrichmentStatus(): String? = prefs.getString(KEY_LAST_ENRICHMENT_STATUS, null)

    fun recordEnrichmentStatus(status: String) {
        prefs.edit().putString(KEY_LAST_ENRICHMENT_STATUS, status).apply()
        _lastEnrichmentStatus.value = status
    }

    fun getEnrichmentCheckpointCdId(): Long = prefs.getLong(KEY_ENRICHMENT_CHECKPOINT_ID, 0L)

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
