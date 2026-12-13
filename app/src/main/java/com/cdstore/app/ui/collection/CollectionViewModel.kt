// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.collection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.local.AppPreferences
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.data.repository.DeletedCdsSnapshot
import com.cdstore.app.ui.stats.CollectionStatsEngine
import com.cdstore.app.ui.stats.RandomPickMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CollectionUiState(
    val ownedCount: Int = 0,
    val wishlistCount: Int = 0,
    val totalDiscs: Int = 0,
    val uniqueArtistsCount: Int = 0,
    val totalSpent: Double? = null,
    val items: List<CdSummary> = emptyList(),
    val groupedSections: List<CdGroupSection> = emptyList(),
    val filter: CollectionFilterState = CollectionFilterState(),
    val availableLocations: List<String> = emptyList(),
    val availableGenres: List<String> = emptyList(),
    val availableTags: List<String> = emptyList(),
    val isLoading: Boolean = true
)

private data class LibrarySnapshot(
    val summaries: List<CdSummary>,
    val ownedCount: Int,
    val wishlistCount: Int,
    val totalDiscs: Int,
    val uniqueArtistsCount: Int,
    val totalSpent: Double?,
    val availableLocations: List<String>,
    val availableGenres: List<String>,
    val availableTags: List<String>
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class CollectionViewModel(
    private val repository: CdRepository,
    private val appPreferences: AppPreferences? = null
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isGridView = MutableStateFlow(appPreferences?.isGridView() ?: false)
    val isGridView: StateFlow<Boolean> = _isGridView.asStateFlow()

    private val nonQueryFilterFlow = MutableStateFlow(
        CollectionFilterState(
            sortOption = SortOption.fromName(appPreferences?.getSortOptionName()),
            groupMode = GroupMode.fromName(appPreferences?.getGroupModeName())
        )
    )

    private val _randomPick = MutableStateFlow<CdEntity?>(null)
    val randomPick: StateFlow<CdEntity?> = _randomPick.asStateFlow()

    private val _randomMode = MutableStateFlow(RandomPickMode.ANY)
    val randomMode: StateFlow<RandomPickMode> = _randomMode.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedIds: StateFlow<Set<Long>> = _selectedIds.asStateFlow()

    val pendingUndoDelete: StateFlow<DeletedCdsSnapshot?> = repository.pendingUndoDelete

    @Volatile
    private var latestSummaries: List<CdSummary> = emptyList()

    // Recomputes library KPIs and filter options only when the underlying Room data changes
    private val librarySnapshotFlow = repository.observeAllSummaries()
        .map { summaries ->
            latestSummaries = summaries
            buildSnapshot(summaries)
        }
        .flowOn(Dispatchers.Default)

    private val debouncedQueryFlow = _searchQuery
        .map { it.trim() }
        .distinctUntilChanged()
        .debounce { query -> if (query.isEmpty()) 0L else 150L }

    private val effectiveFilterAndTrackHitsFlow = combine(
        nonQueryFilterFlow,
        debouncedQueryFlow
    ) { baseFilter, query ->
        baseFilter.copy(query = query)
    }.mapLatest { filter ->
        val trackCdIds = if (filter.query.isNotEmpty()) {
            repository.findCdIdsMatchingTrackTitle(filter.query)
        } else {
            emptySet()
        }
        filter to trackCdIds
    }.flowOn(Dispatchers.IO)

    val uiState: StateFlow<CollectionUiState> = combine(
        librarySnapshotFlow,
        effectiveFilterAndTrackHitsFlow
    ) { snapshot, (filter, matchingTrackCdIds) ->
        val filtered = CollectionFilterEngine.applySummaries(
            items = snapshot.summaries,
            filter = filter,
            matchingTrackCdIds = matchingTrackCdIds
        )
        val sections = if (filter.groupMode != GroupMode.NONE) {
            CollectionFilterEngine.groupSummaries(filtered, filter.groupMode)
        } else {
            emptyList()
        }
        CollectionUiState(
            ownedCount = snapshot.ownedCount,
            wishlistCount = snapshot.wishlistCount,
            totalDiscs = snapshot.totalDiscs,
            uniqueArtistsCount = snapshot.uniqueArtistsCount,
            totalSpent = snapshot.totalSpent,
            items = filtered,
            groupedSections = sections,
            filter = filter,
            availableLocations = snapshot.availableLocations,
            availableGenres = snapshot.availableGenres,
            availableTags = snapshot.availableTags,
            isLoading = false
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = CollectionUiState()
        )

    fun updateQuery(query: String) {
        _searchQuery.value = query
    }

    fun setShowWishlist(showWishlist: Boolean) {
        _selectedIds.value = emptySet()
        nonQueryFilterFlow.update { it.copy(showWishlist = showWishlist) }
    }

    fun updateLoanedOutOnly(only: Boolean) = nonQueryFilterFlow.update { it.copy(loanedOutOnly = only) }
    fun updateUnrippedOnly(only: Boolean) = nonQueryFilterFlow.update {
        it.copy(unrippedOnly = only, rippedOnly = if (only) false else it.rippedOnly)
    }
    fun updateRippedOnly(only: Boolean) = nonQueryFilterFlow.update {
        it.copy(rippedOnly = only, unrippedOnly = if (only) false else it.unrippedOnly)
    }
    fun updateArtistFilter(artist: String?) = nonQueryFilterFlow.update { it.copy(selectedArtist = artist) }
    fun updateDecadeFilter(decade: Int?) = nonQueryFilterFlow.update { it.copy(selectedDecade = decade) }

    fun updateGroupMode(mode: GroupMode) {
        appPreferences?.setGroupModeName(mode.name)
        nonQueryFilterFlow.update { it.copy(groupMode = mode) }
    }

    fun updateSort(sortOption: SortOption) {
        appPreferences?.setSortOptionName(sortOption.name)
        nonQueryFilterFlow.update { it.copy(sortOption = sortOption) }
    }

    fun updateConditionFilter(condition: CdCondition?) = nonQueryFilterFlow.update { it.copy(selectedCondition = condition) }
    fun updateLocationFilter(location: String?) = nonQueryFilterFlow.update { it.copy(selectedLocation = location) }
    fun updateGenreFilter(genre: String?) = nonQueryFilterFlow.update { it.copy(selectedGenre = genre) }
    fun updateTagFilter(tag: String?) = nonQueryFilterFlow.update { it.copy(selectedTag = tag) }
    fun updateMinRating(minRating: Int) = nonQueryFilterFlow.update { it.copy(minRating = minRating.coerceIn(0, 5)) }

    fun applyDrillDownFilter(
        showWishlist: Boolean = false,
        loanedOutOnly: Boolean = false,
        rippedOnly: Boolean = false,
        unrippedOnly: Boolean = false,
        artist: String? = null,
        genre: String? = null,
        location: String? = null,
        condition: CdCondition? = null,
        tag: String? = null,
        decade: Int? = null
    ) {
        _selectedIds.value = emptySet()
        _searchQuery.value = ""
        nonQueryFilterFlow.update { current ->
            current.copy(
                showWishlist = showWishlist,
                loanedOutOnly = loanedOutOnly,
                rippedOnly = rippedOnly,
                unrippedOnly = unrippedOnly,
                selectedArtist = artist,
                selectedGenre = genre,
                selectedLocation = location,
                selectedCondition = condition,
                selectedTag = tag,
                selectedDecade = decade,
                minRating = 0,
                groupMode = GroupMode.NONE
            )
        }
    }

    fun clearFilters() {
        appPreferences?.setGroupModeName(GroupMode.NONE.name)
        nonQueryFilterFlow.update {
            it.copy(
                selectedArtist = null,
                selectedDecade = null,
                selectedCondition = null,
                selectedLocation = null,
                selectedGenre = null,
                selectedTag = null,
                loanedOutOnly = false,
                unrippedOnly = false,
                rippedOnly = false,
                minRating = 0,
                groupMode = GroupMode.NONE
            )
        }
    }

    fun toggleSelection(cdId: Long) {
        _selectedIds.update { current ->
            if (cdId in current) current - cdId else current + cdId
        }
    }

    fun selectAllVisible() {
        val visibleIds = uiState.value.items.map { it.cd.id }.toSet()
        _selectedIds.value = visibleIds
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
    }

    fun bulkMoveToLocation(location: String) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.bulkUpdateLocation(ids, location)
            _selectedIds.value = emptySet()
        }
    }

    fun bulkAddTag(tag: String) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty() || tag.isBlank()) return
        viewModelScope.launch {
            repository.bulkAddTag(ids, tag)
            _selectedIds.value = emptySet()
        }
    }

    fun bulkUpdateCondition(condition: CdCondition) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.bulkUpdateCondition(ids, condition)
            _selectedIds.value = emptySet()
        }
    }

    fun bulkMarkRipped(isRipped: Boolean, ripFormat: String) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.bulkMarkRipped(ids, isRipped, ripFormat)
            _selectedIds.value = emptySet()
        }
    }

    fun bulkSetWishlist(isWishlist: Boolean) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.bulkUpdateWishlist(ids, isWishlist)
            _selectedIds.value = emptySet()
        }
    }

    fun bulkDeleteSelected() {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.bulkDeleteCdsForUndo(ids)
            _selectedIds.value = emptySet()
        }
    }

    fun undoDelete() {
        viewModelScope.launch {
            repository.undoPendingDelete()
        }
    }

    fun dismissUndoDelete() {
        viewModelScope.launch {
            repository.dismissPendingUndoDelete()
        }
    }

    fun toggleViewMode() {
        _isGridView.update { current ->
            val next = !current
            appPreferences?.setGridView(next)
            next
        }
    }

    fun spinRandomCd(mode: RandomPickMode = _randomMode.value) {
        _randomMode.value = mode
        _randomPick.value = CollectionStatsEngine.pickRandomCdEntity(
            allCds = latestSummaries.map { it.cd },
            mode = mode,
            excludeCdId = _randomPick.value?.id
        )
    }

    fun dismissRandomPick() {
        _randomPick.value = null
    }

    fun markRandomPickPlayed(cdId: Long) {
        viewModelScope.launch {
            repository.recordPlay(cdId)
        }
    }

    private fun buildSnapshot(summaries: List<CdSummary>): LibrarySnapshot {
        var ownedCount = 0
        var wishlistCount = 0
        var totalDiscs = 0
        var totalSpentSum = 0.0
        var hasPrice = false
        val uniqueArtists = HashSet<String>()
        val locationsByKey = LinkedHashMap<String, String>()
        val genresByKey = LinkedHashMap<String, String>()
        val tagsByKey = LinkedHashMap<String, String>()

        for (summary in summaries) {
            val cd = summary.cd
            if (cd.isWishlist) {
                wishlistCount++
            } else {
                ownedCount++
                totalDiscs += cd.discCount.coerceAtLeast(1)
                uniqueArtists.add(cd.artist.trim().lowercase())
                cd.purchasePrice?.let {
                    totalSpentSum += it
                    hasPrice = true
                }
            }

            val loc = cd.location.trim()
            if (loc.isNotEmpty()) {
                locationsByKey.putIfAbsent(loc.lowercase(), loc)
            }
            val rawGenre = cd.genre
            if (!rawGenre.isNullOrBlank()) {
                for (part in rawGenre.split(',')) {
                    val trimmed = part.trim()
                    if (trimmed.isNotEmpty()) {
                        genresByKey.putIfAbsent(trimmed.lowercase(), trimmed)
                    }
                }
            }
            if (cd.tags.isNotBlank()) {
                for (part in cd.tags.split(',')) {
                    val trimmed = part.trim()
                    if (trimmed.isNotEmpty()) {
                        tagsByKey.putIfAbsent(trimmed.lowercase(), trimmed)
                    }
                }
            }
        }

        return LibrarySnapshot(
            summaries = summaries,
            ownedCount = ownedCount,
            wishlistCount = wishlistCount,
            totalDiscs = totalDiscs,
            uniqueArtistsCount = uniqueArtists.size,
            totalSpent = if (hasPrice) totalSpentSum else null,
            availableLocations = locationsByKey.values.sortedWith(String.CASE_INSENSITIVE_ORDER),
            availableGenres = genresByKey.values.sortedWith(String.CASE_INSENSITIVE_ORDER),
            availableTags = tagsByKey.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
        )
    }

    companion object {
        fun factory(
            repository: CdRepository,
            appPreferences: AppPreferences? = null
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CollectionViewModel(repository, appPreferences) as T
                }
            }
    }
}
