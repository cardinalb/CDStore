// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cdstore.app.R
import com.cdstore.app.data.backup.LoanReminderWorker
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.AppPreferences
import com.cdstore.app.data.local.AppThemeMode
import com.cdstore.app.data.remote.MusicBrainzUserAgent
import com.cdstore.app.data.remote.UserAgentPreferences
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.data.repository.StorageUsageSummary
import com.cdstore.app.util.AppInfo
import com.cdstore.app.widget.CdStoreWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Application settings and library-maintenance screen.
 *
 * Reads and persists user preferences directly through [AppPreferences] and [UserAgentPreferences],
 * and invokes [CdRepository] for storage inspection, orphan media cleanup, and bulk shelf/tag
 * rename/merge operations.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    repository: CdRepository,
    appPreferences: AppPreferences,
    userAgentPreferences: UserAgentPreferences,
    onNavigateBack: () -> Unit,
    onOpenAbout: () -> Unit = {}
) {
    // --- State, Persistence & Permission Launchers ---

    val appearance by appPreferences.appearanceSettings.collectAsStateWithLifecycle()
    val distinctLocations by repository.observeDistinctLocations().collectAsStateWithLifecycle(initialValue = emptyList())
    val distinctTags by repository.observeDistinctTags().collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var storageUsage by remember { mutableStateOf<StorageUsageSummary?>(null) }
    var isCleaningStorage by remember { mutableStateOf(false) }
    var storageCleanBanner by remember { mutableStateOf<String?>(null) }

    var discogsTokenInput by remember { mutableStateOf("") }
    var showDiscogsToken by remember { mutableStateOf(false) }
    var discogsStatusMessage by remember { mutableStateOf<String?>(null) }
    var discogsStatusIsError by remember { mutableStateOf(false) }

    var renameLocationTarget by remember { mutableStateOf<String?>(null) }
    var renameTagTarget by remember { mutableStateOf<String?>(null) }
    var shelfTagStatus by remember { mutableStateOf<String?>(null) }

    // Run disk scan and Android Keystore decryption off the main thread on initial entry.
    LaunchedEffect(Unit) {
        storageUsage = repository.inspectStorageUsage()
        discogsTokenInput = withContext(Dispatchers.IO) { appPreferences.getDiscogsToken() }
    }

    var contactInput by remember { mutableStateOf(userAgentPreferences.getContact()) }
    var activeUserAgent by remember { mutableStateOf(userAgentPreferences.currentUserAgent()) }
    var userAgentSavedNote by remember { mutableStateOf(false) }

    var loanRemindersEnabled by remember { mutableStateOf(appPreferences.isLoanReminderEnabled()) }
    var loanReminderDays by remember { mutableStateOf(appPreferences.getLoanReminderDays()) }

    // Only enable and schedule LoanReminderWorker once POST_NOTIFICATIONS is granted on Android 13+.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            loanRemindersEnabled = true
            appPreferences.setLoanReminderEnabled(true)
            LoanReminderWorker.applySchedule(context, true)
        }
    }

    // --- Screen Layout ---

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_settings)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // --- 1. Appearance, Layout Density & Currency ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Appearance & Display",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = "Theme",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = appearance.themeMode == mode,
                                    onClick = { appPreferences.setThemeMode(mode) },
                                    label = { Text(mode.label) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        // Material You wallpaper dynamic colors are only supported on Android 12 (API 31)+.
                        val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Material You Dynamic Colors",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = if (supportsDynamicColor) {
                                        "Match app colors to your phone's wallpaper"
                                    } else {
                                        "Requires Android 12 or newer"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = appearance.dynamicColor,
                                onCheckedChange = { appPreferences.setDynamicColor(it) },
                                enabled = supportsDynamicColor
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Compact List View",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Fit more CDs on screen when browsing large collections",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = appearance.compactList,
                                onCheckedChange = { appPreferences.setCompactList(it) }
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Currency",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            AppCurrency.entries.forEach { curr ->
                                FilterChip(
                                    selected = appearance.currency == curr,
                                    onClick = {
                                        appPreferences.setCurrency(curr)
                                        // Refresh home screen widgets so formatted portfolio values reflect the new currency.
                                        CdStoreWidgetProvider.requestUpdate(context)
                                    },
                                    label = { Text(curr.displayLabel) }
                                )
                            }
                        }
                    }
                }

                // --- 2. Overdue Loan Reminders (WorkManager) ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Overdue Loan Reminders",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Notify when a loaned CD has been out longer than your threshold",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = loanRemindersEnabled,
                                onCheckedChange = { enable ->
                                    if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        loanRemindersEnabled = enable
                                        appPreferences.setLoanReminderEnabled(enable)
                                        LoanReminderWorker.applySchedule(context, enable)
                                    }
                                }
                            )
                        }
                        if (loanRemindersEnabled) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Remind after",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(14, 30, 60).forEach { days ->
                                    FilterChip(
                                        selected = loanReminderDays == days,
                                        onClick = {
                                            loanReminderDays = days
                                            appPreferences.setLoanReminderDays(days)
                                        },
                                        label = { Text("$days days") }
                                    )
                                }
                            }
                        }
                    }
                }

                // --- 3. Discogs Personal Access Token (Keystore-Encrypted) ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Discogs API Token (Optional)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Paste a free Discogs Personal Access Token (from discogs.com/settings/developers) to enable barcode/cat# fallback, market value estimates, and Discogs collection import. Stored encrypted in Android Keystore.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = discogsTokenInput,
                            onValueChange = {
                                discogsTokenInput = it
                                discogsStatusMessage = null
                            },
                            label = { Text("Discogs Personal Access Token") },
                            singleLine = true,
                            visualTransformation = if (showDiscogsToken) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                autoCorrectEnabled = false
                            ),
                            trailingIcon = {
                                IconButton(onClick = { showDiscogsToken = !showDiscogsToken }) {
                                    Icon(
                                        imageVector = if (showDiscogsToken) {
                                            Icons.Filled.VisibilityOff
                                        } else {
                                            Icons.Filled.Visibility
                                        },
                                        contentDescription = if (showDiscogsToken) "Hide token" else "Show token"
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (!discogsStatusMessage.isNullOrBlank()) {
                                Text(
                                    text = discogsStatusMessage.orEmpty(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (discogsStatusIsError) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                Spacer(modifier = Modifier.width(1.dp))
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        // Encrypt/persist on IO; if Keystore fails, setDiscogsToken returns false and preserves prior state.
                                        val ok = withContext(Dispatchers.IO) {
                                            appPreferences.setDiscogsToken(discogsTokenInput)
                                        }
                                        if (ok) {
                                            // Re-read to reflect trimmed/normalized storage value in the text field.
                                            discogsTokenInput = withContext(Dispatchers.IO) {
                                                appPreferences.getDiscogsToken()
                                            }
                                            discogsStatusIsError = false
                                            discogsStatusMessage = if (discogsTokenInput.isBlank()) "Cleared" else "Token saved!"
                                        } else {
                                            discogsStatusIsError = true
                                            discogsStatusMessage = "Android Keystore error — previous token preserved."
                                        }
                                    }
                                }
                            ) {
                                Text("Save Token")
                            }
                        }
                    }
                }

                // --- 4. MusicBrainz User-Agent Contact ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "MusicBrainz API Contact",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "MusicBrainz requires a User-Agent header with app name, version, and maintainer contact (email or URL) on every request.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Active header: $activeUserAgent",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = contactInput,
                            onValueChange = {
                                contactInput = it
                                userAgentSavedNote = false
                            },
                            label = { Text("Contact email or URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (userAgentSavedNote) {
                                Text(
                                    text = "Saved!",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Spacer(modifier = Modifier.width(1.dp))
                            }
                            OutlinedButton(
                                onClick = {
                                    userAgentPreferences.setContact(contactInput)
                                    // Re-read normalized contact (falls back to default if blank) so the preview matches HTTP headers.
                                    contactInput = userAgentPreferences.getContact()
                                    activeUserAgent = MusicBrainzUserAgent.format(contact = contactInput)
                                    userAgentSavedNote = true
                                }
                            ) {
                                Text("Update Contact")
                            }
                        }
                    }
                }

                // --- 5. Storage Usage & Orphan Media Cleaner ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Storage & Orphan Media Cleaner",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        val usage = storageUsage
                        if (usage == null) {
                            Text(
                                text = "Calculating storage usage...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                text = "Covers (${usage.coverCount}): ${formatBytes(usage.coverBytes)} • " +
                                    "Photos (${usage.photoCount}): ${formatBytes(usage.photoBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Orphaned files (${usage.orphanCount}): ${formatBytes(usage.orphanBytes)} • " +
                                    "Caches: ${formatBytes(usage.cacheBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (usage.orphanCount > 0) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        if (!storageCleanBanner.isNullOrBlank()) {
                            Text(
                                text = storageCleanBanner.orEmpty(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    isCleaningStorage = true
                                    val result = repository.cleanOrphanMediaAndCache()
                                    // Re-scan after deletion so the displayed file counts and byte totals update immediately.
                                    storageUsage = repository.inspectStorageUsage()
                                    storageCleanBanner = "Removed ${result.deletedOrphansCount} orphan file(s) and freed ${formatBytes(result.freedBytes)}."
                                    isCleaningStorage = false
                                }
                            },
                            enabled = !isCleaningStorage && storageUsage != null,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.CleaningServices, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (isCleaningStorage) "Cleaning..." else "Clean Orphans & Cache")
                        }
                    }
                }

                // --- 5b. Global Shelf & Tag Manager ---
                if (distinctLocations.isNotEmpty() || distinctTags.isNotEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Shelf & Tag Manager",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Rename or merge shelf names and tags across your entire library in one step.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!shelfTagStatus.isNullOrBlank()) {
                                Text(
                                    text = shelfTagStatus.orEmpty(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (distinctLocations.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.LocationOn, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(
                                        text = "Shelves (${distinctLocations.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    distinctLocations.forEach { loc ->
                                        FilterChip(
                                            selected = false,
                                            onClick = { renameLocationTarget = loc },
                                            label = { Text(loc) },
                                            trailingIcon = { Icon(Icons.Filled.Edit, contentDescription = "Rename $loc") }
                                        )
                                    }
                                }
                            }
                            if (distinctLocations.isNotEmpty() && distinctTags.isNotEmpty()) {
                                HorizontalDivider()
                            }
                            if (distinctTags.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Label, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(
                                        text = "Tags (${distinctTags.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    distinctTags.forEach { tag ->
                                        FilterChip(
                                            selected = false,
                                            onClick = { renameTagTarget = tag },
                                            label = { Text("#$tag") },
                                            trailingIcon = { Icon(Icons.Filled.Edit, contentDescription = "Rename #$tag") }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // --- 6. About CDStore ---
                Card(
                    onClick = onOpenAbout,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.title_about),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = AppInfo.fullVersionLabel(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Open About CDStore",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // --- Shelf & Tag Rename / Merge / Remove Dialogs ---

    renameLocationTarget?.let { oldLoc ->
        var newLocInput by remember(oldLoc) { mutableStateOf(oldLoc) }
        AlertDialog(
            onDismissRequest = { renameLocationTarget = null },
            title = { Text("Rename or Merge Shelf") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Every CD currently on \"$oldLoc\" will be moved to the new shelf name (matching an existing name merges them).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newLocInput,
                        onValueChange = { newLocInput = it },
                        label = { Text("New Shelf Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val updated = repository.renameOrMergeLocation(oldLoc, newLocInput)
                            shelfTagStatus = "Moved $updated CD(s) from \"$oldLoc\" to \"${newLocInput.trim()}\"."
                            renameLocationTarget = null
                        }
                    },
                    // Case-sensitive check allows casing-only fixes (e.g., "shelf a" -> "Shelf A").
                    enabled = newLocInput.isNotBlank() && !newLocInput.trim().equals(oldLoc.trim(), ignoreCase = false)
                ) {
                    Text("Apply")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameLocationTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    renameTagTarget?.let { oldTag ->
        var newTagInput by remember(oldTag) { mutableStateOf(oldTag) }
        AlertDialog(
            onDismissRequest = { renameTagTarget = null },
            title = { Text("Rename, Merge, or Remove Tag") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Rename \"#$oldTag\" across all CDs (matching another tag merges them), or tap Remove to clear it everywhere.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newTagInput,
                        onValueChange = { newTagInput = it },
                        label = { Text("New Tag Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                // Passing null removes the tag from every CD rather than renaming it.
                                val updated = repository.renameOrMergeTag(oldTag, null)
                                shelfTagStatus = "Removed tag \"#$oldTag\" from $updated CD(s)."
                                renameTagTarget = null
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Remove \"#$oldTag\" From All CDs")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val updated = repository.renameOrMergeTag(oldTag, newTagInput)
                            shelfTagStatus = "Updated tag \"#$oldTag\" -> \"#${newTagInput.trim()}\" on $updated CD(s)."
                            renameTagTarget = null
                        }
                    },
                    // Case-sensitive check allows fixing capitalization on an existing tag.
                    enabled = newTagInput.isNotBlank() && !newTagInput.trim().equals(oldTag.trim(), ignoreCase = false)
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTagTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Formats a byte count into KB or MB for storage summary UI.
 * Positive sub-kilobyte totals clamp to `"1 KB"` so non-empty caches do not display as `"0 KB"`.
 */
private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.1f MB", mb)
}
