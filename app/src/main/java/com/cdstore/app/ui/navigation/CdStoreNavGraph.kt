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

@Serializable
data object CollectionRoute

@Serializable
data class ScanRoute(val wishlist: Boolean = false)

@Serializable
data class SearchRoute(val wishlist: Boolean = false)

@Serializable
data object StatsRoute

@Serializable
data object HealthRoute

@Serializable
data object BackupRoute

@Serializable
data object SettingsRoute

@Serializable
data object AboutRoute

@Serializable
data object OpenSourceLicensesRoute

@Serializable
data class DetailRoute(val cdId: Long)

@Serializable
data class AddEditRoute(
    val cdId: Long = -1L,
    val fromDraft: Boolean = false,
    val barcode: String = "",
    val wishlist: Boolean = false,
    val returnToScanner: Boolean = false
)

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

    LaunchedEffect(shortcutAction) {
        when (shortcutAction) {
            MainActivity.ACTION_SCAN -> {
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

    NavHost(
        navController = navController,
        startDestination = CollectionRoute
    ) {
        composable<CollectionRoute> {
            val vm: CollectionViewModel = viewModel(
                factory = CollectionViewModel.factory(repository, app.appPreferences)
            )
            val appearance by app.appPreferences.appearanceSettings.collectAsStateWithLifecycle()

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
                        navController.popBackStack()
                    } else {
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
