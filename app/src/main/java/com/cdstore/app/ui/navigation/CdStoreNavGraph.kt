// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.cdstore.app.CdStoreApplication
import com.cdstore.app.MainActivity
import com.cdstore.app.ui.about.AboutScreen
import com.cdstore.app.ui.about.OpenSourceLicensesScreen
import com.cdstore.app.ui.backup.BackupScreen
import com.cdstore.app.ui.backup.BackupViewModel
import com.cdstore.app.ui.collection.CollectionScreen
import com.cdstore.app.ui.collection.CollectionViewModel
import com.cdstore.app.ui.detail.CdDetailScreen
import com.cdstore.app.ui.detail.CdDetailViewModel
import com.cdstore.app.ui.edit.AddEditCdScreen
import com.cdstore.app.ui.edit.AddEditCdViewModel
import com.cdstore.app.ui.health.LibraryHealthScreen
import com.cdstore.app.ui.health.LibraryHealthViewModel
import com.cdstore.app.ui.scanner.ScanScreen
import com.cdstore.app.ui.scanner.ScanViewModel
import com.cdstore.app.ui.search.CatalogSearchScreen
import com.cdstore.app.ui.search.CatalogSearchViewModel
import com.cdstore.app.ui.settings.SettingsScreen
import com.cdstore.app.ui.stats.StatsDrillDown
import com.cdstore.app.ui.stats.StatsScreen
import com.cdstore.app.ui.stats.StatsViewModel
import kotlinx.serialization.Serializable

// --- Type-Safe Navigation Routes ---

/** Root destination displaying the owned CD collection and wishlist tabs. */
@Serializable
data object CollectionRoute

/** Barcode scanner destination; [wishlist] presets whether scanned items save to the wishlist. */
@Serializable
data class ScanRoute(val wishlist: Boolean = false)

/** Online catalog search (MusicBrainz/Discogs); [wishlist] presets the target list for new entries. */
@Serializable
data class SearchRoute(val wishlist: Boolean = false)

/** Collection statistics and analytics dashboard with interactive drill-downs. */
@Serializable
data object StatsRoute

/** Library health audit screen highlighting missing metadata, artwork, or duplicates. */
@Serializable
data object HealthRoute

/** Local export/import and Google Drive backup sync screen. */
@Serializable
data object BackupRoute

/** App preferences (theme, currency, User-Agent, scanner, and catalog settings). */
@Serializable
data object SettingsRoute

/** App version, diagnostics, and project info screen. */
@Serializable
data object AboutRoute

/** Third-party open-source attribution and license notices screen. */
@Serializable
data object OpenSourceLicensesRoute

/** Detail view for a single CD identified by its Room primary key [cdId]. */
@Serializable
data class DetailRoute(val cdId: Long)

/**
 * Create-or-edit form destination.
 *
 * @property cdId Existing CD primary key to edit, or `-1L` when creating a new CD.
 * @property fromDraft When `true`, consumes the one-shot [CdStoreApplication.pendingLookupDraft]
 *   populated by [ScanRoute] or [SearchRoute] to prefill the form.
 * @property barcode Optional prefilled barcode when falling back from scanner to manual entry.
 * @property wishlist Initial wishlist flag for newly created CDs.
 * @property returnToScanner When `true` (batch scan mode), saving pops directly back to the
 *   scanner instead of opening the newly saved CD's detail screen.
 */
@Serializable
data class AddEditRoute(
    val cdId: Long = -1L,
    val fromDraft: Boolean = false,
    val barcode: String = "",
    val wishlist: Boolean = false,
    val returnToScanner: Boolean = false
)

/**
 * Root Compose [NavHost] wiring all app screens, ViewModel factories, deep-link intents,
 * and cross-screen state handoffs.
 *
 * Cross-screen handoff mechanisms owned here:
 * - **Shortcut & widget deep-links**: [shortcutAction] and [openCdId] are consumed once before
 *   navigating so recompositions or configuration changes never replay them.
 * - **Random picker trigger**: `ACTION_RANDOM` pops to [CollectionRoute] and flips an in-memory
 *   flag consumed by `CollectionScreen`.
 * - **Stats drill-downs**: `StatsScreen` stores a [StatsDrillDown] target and pops back to
 *   [CollectionRoute], where a `LaunchedEffect` applies the filter to `CollectionViewModel`.
 * - **Lookup drafts**: Scan/Search write rich metadata to [CdStoreApplication.pendingLookupDraft]
 *   and navigate to [AddEditRoute] with `fromDraft = true`, which consumes it once per back-stack entry.
 */
@Composable
fun CdStoreNavGraph(
    app: CdStoreApplication,
    shortcutAction: String? = null,
    onConsumeShortcutAction: () -> Unit = {},
    openCdId: Long? = null,
    onConsumeOpenCdId: () -> Unit = {}
) {
    val navController = rememberNavController()
    val repository = app.repository
    var triggerRandomPicker by remember { mutableStateOf(false) }
    var pendingStatsDrillDown by remember { mutableStateOf<StatsDrillDown?>(null) }

    // --- Deep-Link & Shortcut Dispatch ---

    LaunchedEffect(shortcutAction) {
        when (shortcutAction) {
            MainActivity.ACTION_SCAN -> {
                // Consume before navigating so a recomposition cannot enqueue a duplicate transition.
                onConsumeShortcutAction()
                navController.navigate(ScanRoute()) {
                    launchSingleTop = true
                }
            }
            MainActivity.ACTION_SEARCH -> {
                onConsumeShortcutAction()
                navController.navigate(SearchRoute()) {
                    launchSingleTop = true
                }
            }
            MainActivity.ACTION_RANDOM -> {
                onConsumeShortcutAction()
                // Return to the collection root before triggering the random-picker sheet/dialog.
                navController.popBackStack(CollectionRoute, inclusive = false)
                triggerRandomPicker = true
            }
        }
    }

    LaunchedEffect(openCdId) {
        val id = openCdId ?: return@LaunchedEffect
        onConsumeOpenCdId()
        navController.navigate(DetailRoute(id)) {
            launchSingleTop = true
        }
    }

    // --- Navigation Graph Destinations ---

    NavHost(
        navController = navController,
        startDestination = CollectionRoute
    ) {
        composable<CollectionRoute> {
            val vm: CollectionViewModel = viewModel(
                factory = CollectionViewModel.factory(repository, app.appPreferences)
            )
            val appearance by app.appPreferences.appearanceSettings.collectAsStateWithLifecycle()

            // Consume one-shot drill-down filters handed off from StatsScreen when popping back.
            LaunchedEffect(pendingStatsDrillDown) {
                val drill = pendingStatsDrillDown ?: return@LaunchedEffect
                pendingStatsDrillDown = null
                when (drill) {
                    StatsDrillDown.Wishlist -> vm.applyDrillDownFilter(showWishlist = true)
                    StatsDrillDown.LoanedOut -> vm.applyDrillDownFilter(loanedOutOnly = true)
                    StatsDrillDown.Ripped -> vm.applyDrillDownFilter(rippedOnly = true)
                    is StatsDrillDown.Artist -> vm.applyDrillDownFilter(artist = drill.artist)
                    is StatsDrillDown.Genre -> vm.applyDrillDownFilter(genre = drill.genre)
                    is StatsDrillDown.Location -> vm.applyDrillDownFilter(location = drill.location)
                    is StatsDrillDown.Condition -> vm.applyDrillDownFilter(condition = drill.condition)
                    is StatsDrillDown.Tag -> vm.applyDrillDownFilter(tag = drill.tag)
                    is StatsDrillDown.Decade -> vm.applyDrillDownFilter(decade = drill.decadeStart)
                }
            }

            CollectionScreen(
                viewModel = vm,
                mediaStore = app.mediaStore,
                compactList = appearance.compactList,
                onToggleCompactList = { app.appPreferences.setCompactList(it) },
                triggerRandomPicker = triggerRandomPicker,
                onRandomPickerHandled = { triggerRandomPicker = false },
                onOpenScanner = { isWishlist -> navController.navigate(ScanRoute(wishlist = isWishlist)) },
                onOpenCatalogSearch = { isWishlist -> navController.navigate(SearchRoute(wishlist = isWishlist)) },
                onAddManual = { isWishlist ->
                    navController.navigate(AddEditRoute(wishlist = isWishlist))
                },
                onOpenCdDetail = { cdId -> navController.navigate(DetailRoute(cdId)) },
                onOpenStats = { navController.navigate(StatsRoute) },
                onOpenLibraryHealth = { navController.navigate(HealthRoute) },
                onOpenBackup = { navController.navigate(BackupRoute) },
                onOpenSettings = { navController.navigate(SettingsRoute) },
                onOpenAbout = {
                    navController.navigate(AboutRoute) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable<ScanRoute> { entry ->
            val args = entry.toRoute<ScanRoute>()
            val vm: ScanViewModel = viewModel(
                factory = ScanViewModel.factory(repository, initialWishlist = args.wishlist)
            )
            ScanScreen(
                viewModel = vm,
                mediaStore = app.mediaStore,
                appPreferences = app.appPreferences,
                onNavigateBack = { navController.popBackStack() },
                onDraftReady = { draft, returnToScanner ->
                    // Hand off large lookup details via Application cache rather than route args.
                    app.pendingLookupDraft = draft
                    navController.navigate(
                        AddEditRoute(
                            fromDraft = true,
                            wishlist = args.wishlist,
                            returnToScanner = returnToScanner
                        )
                    )
                },
                onOpenExistingCd = { cdId ->
                    navController.navigate(DetailRoute(cdId))
                },
                onAddManualWithBarcode = { barcode ->
                    navController.navigate(
                        AddEditRoute(
                            barcode = barcode,
                            wishlist = args.wishlist
                        )
                    )
                },
                onOpenCatalogSearch = {
                    navController.navigate(SearchRoute(wishlist = args.wishlist))
                }
            )
        }

        composable<SearchRoute> { entry ->
            val args = entry.toRoute<SearchRoute>()
            val vm: CatalogSearchViewModel = viewModel(
                factory = CatalogSearchViewModel.factory(repository)
            )
            CatalogSearchScreen(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
                onDraftReady = { draft ->
                    app.pendingLookupDraft = draft
                    navController.navigate(AddEditRoute(fromDraft = true, wishlist = args.wishlist))
                },
                onAddManual = {
                    navController.navigate(AddEditRoute(wishlist = args.wishlist))
                }
            )
        }

        composable<StatsRoute> {
            val vm: StatsViewModel = viewModel(
                factory = StatsViewModel.factory(repository)
            )
            StatsScreen(
                viewModel = vm,
                mediaStore = app.mediaStore,
                onNavigateBack = { navController.popBackStack() },
                onOpenCdDetail = { cdId -> navController.navigate(DetailRoute(cdId)) },
                onOpenLibraryHealth = { navController.navigate(HealthRoute) },
                onDrillDown = { drill ->
                    // Stage the filter target and pop back to CollectionRoute, which applies it.
                    pendingStatsDrillDown = drill
                    navController.popBackStack(CollectionRoute, inclusive = false)
                }
            )
        }

        composable<HealthRoute> {
            val vm: LibraryHealthViewModel = viewModel(
                factory = LibraryHealthViewModel.factory(repository, app.appPreferences)
            )
            LibraryHealthScreen(
                viewModel = vm,
                mediaStore = app.mediaStore,
                onNavigateBack = { navController.popBackStack() },
                onOpenCdDetail = { cdId -> navController.navigate(DetailRoute(cdId)) }
            )
        }

        composable<DetailRoute> { entry ->
            val args = entry.toRoute<DetailRoute>()
            val vm: CdDetailViewModel = viewModel(
                factory = CdDetailViewModel.factory(repository, args.cdId)
            )
            CdDetailScreen(
                viewModel = vm,
                mediaStore = app.mediaStore,
                onNavigateBack = { navController.popBackStack() },
                onEditCd = { id -> navController.navigate(AddEditRoute(cdId = id)) }
            )
        }

        composable<AddEditRoute> { entry ->
            val args = entry.toRoute<AddEditRoute>()
            val cdId = args.cdId.takeIf { it > 0L }
            val barcode = args.barcode.ifBlank { null }

            // Keyed by NavBackStackEntry.id so the one-shot lookup draft is consumed exactly once
            // for this screen visit and retained across recompositions.
            val initialDraft = remember(entry.id) {
                if (args.fromDraft) app.consumePendingLookupDraft() else null
            }

            val vm: AddEditCdViewModel = viewModel(
                factory = AddEditCdViewModel.factory(
                    repository = repository,
                    existingCdId = cdId,
                    initialDraft = initialDraft,
                    initialBarcode = barcode,
                    initialWishlist = args.wishlist
                )
            )
            AddEditCdScreen(
                viewModel = vm,
                mediaStore = app.mediaStore,
                onNavigateBack = { navController.popBackStack() },
                onSaved = { savedId ->
                    if (args.returnToScanner) {
                        // Batch scanning flow: return immediately to ScanScreen for the next CD.
                        navController.popBackStack()
                    } else {
                        // Open the saved CD while clearing intermediate Scan/Search/AddEdit entries
                        // so Back returns directly to the Collection screen.
                        navController.navigate(DetailRoute(savedId)) {
                            popUpTo(CollectionRoute) { inclusive = false }
                        }
                    }
                },
                onOpenExistingCd = { existingId ->
                    navController.navigate(DetailRoute(existingId))
                }
            )
        }

        composable<BackupRoute> {
            val vm: BackupViewModel = viewModel(
                factory = BackupViewModel.factory(repository)
            )
            BackupScreen(
                viewModel = vm,
                appPreferences = app.appPreferences,
                onNavigateBack = { navController.popBackStack() },
                onOpenSettings = { navController.navigate(SettingsRoute) },
                onOpenAbout = {
                    navController.navigate(AboutRoute) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable<SettingsRoute> {
            SettingsScreen(
                repository = repository,
                appPreferences = app.appPreferences,
                userAgentPreferences = app.userAgentPreferences,
                onNavigateBack = { navController.popBackStack() },
                onOpenAbout = {
                    navController.navigate(AboutRoute) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable<AboutRoute> {
            AboutScreen(
                onNavigateBack = { navController.popBackStack() },
                onOpenLicenses = {
                    navController.navigate(OpenSourceLicensesRoute) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable<OpenSourceLicensesRoute> {
            OpenSourceLicensesScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
}
