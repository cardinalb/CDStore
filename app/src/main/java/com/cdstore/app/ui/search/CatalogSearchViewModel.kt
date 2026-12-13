// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.data.remote.ReleaseSearchCandidate
import com.cdstore.app.data.repository.CdRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Immutable UI state for [CatalogSearchScreen].
 *
 * Holds the raw remote [results] alongside optional client-side [selectedCountry] and
 * [selectedDecade] filters so users can narrow pressing candidates instantly without re-querying
 * MusicBrainz or Discogs.
 *
 * @property ownedMbids MusicBrainz release IDs already present in the local library, used to badge duplicates.
 * @property resolvedDraft One-shot full release details ready to hand off to the add/edit screen.
 */
data class CatalogSearchUiState(
    val titleQuery: String = "",
    val artistQuery: String = "",
    val catalogNumberQuery: String = "",
    val selectedCountry: String? = null,
    val selectedDecade: Int? = null,
    val isSearching: Boolean = false,
    val isLoadingDetails: Boolean = false,
    val hasSearched: Boolean = false,
    val results: List<ReleaseSearchCandidate> = emptyList(),
    val ownedMbids: Set<String> = emptySet(),
    val errorMessage: String? = null,
    val resolvedDraft: CdLookupDetails? = null
) {
    /** Sorted distinct country codes/names present across all raw [results]. */
    val availableCountries: List<String>
        get() = results.mapNotNull { it.country?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
            .sorted()

    /** Sorted distinct release decades (e.g. `1980`, `1990`) derived from [results]. */
    val availableDecades: List<Int>
        get() = results.mapNotNull { it.releaseYear?.let { y -> (y / 10) * 10 } }
            .distinct()
            .sorted()

    /** Subset of [results] matching both active country and decade filter chips (if selected). */
    val filteredResults: List<ReleaseSearchCandidate>
        get() = results.filter { candidate ->
            val countryOk = selectedCountry == null ||
                candidate.country.equals(selectedCountry, ignoreCase = true)
            val decadeOk = selectedDecade == null ||
                candidate.releaseYear?.let { (it / 10) * 10 == selectedDecade } == true
            countryOk && decadeOk
        }
}

/**
 * State holder for [CatalogSearchScreen].
 * Orchestrates remote catalog/catalog-number searches, local ownership cross-checks, client-side
 * country/decade filtering, and full detail hydration for a chosen candidate.
 */
class CatalogSearchViewModel(
    private val repository: CdRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(CatalogSearchUiState())
    val uiState: StateFlow<CatalogSearchUiState> = _uiState.asStateFlow()

    fun updateTitle(value: String) {
        _uiState.update { it.copy(titleQuery = value, errorMessage = null) }
    }

    fun updateArtist(value: String) {
        _uiState.update { it.copy(artistQuery = value, errorMessage = null) }
    }

    fun updateCatalogNumber(value: String) {
        _uiState.update { it.copy(catalogNumberQuery = value, errorMessage = null) }
    }

    /** Toggles the client-side country filter chip (re-selecting the active value clears it). */
    fun toggleCountryFilter(country: String?) {
        _uiState.update {
            it.copy(selectedCountry = if (it.selectedCountry == country) null else country)
        }
    }

    /** Toggles the client-side decade filter chip (re-selecting the active value clears it). */
    fun toggleDecadeFilter(decade: Int?) {
        _uiState.update {
            it.copy(selectedDecade = if (it.selectedDecade == decade) null else decade)
        }
    }

    /**
     * Executes a remote catalog search and checks returned candidates against locally owned MBIDs.
     * Routes to catalog-number lookup only when both title and artist fields are blank; otherwise
     * performs a combined artist/title search. Clears any prior country/decade chip selections.
     */
    fun search() {
        val state = _uiState.value
        val hasCatNo = state.catalogNumberQuery.isNotBlank()
        val hasTitleOrArtist = state.titleQuery.isNotBlank() || state.artistQuery.isNotBlank()
        if (!hasCatNo && !hasTitleOrArtist) {
            _uiState.update { it.copy(errorMessage = "Enter an album title, artist name, or catalog number") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSearching = true,
                    errorMessage = null,
                    hasSearched = true,
                    selectedCountry = null,
                    selectedDecade = null
                )
            }
            val result = if (hasCatNo && !hasTitleOrArtist) {
                repository.lookupByCatalogNumber(state.catalogNumberQuery.trim())
            } else {
                repository.searchCatalog(state.titleQuery, state.artistQuery)
            }
            result.fold(
                onSuccess = { candidates ->
                    // Batch-query Room so pressings already in the user's library show an owned badge.
                    val owned = repository.findOwnedMusicBrainzIds(candidates.map { it.mbid })
                    _uiState.update {
                        it.copy(
                            isSearching = false,
                            results = candidates,
                            ownedMbids = owned
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSearching = false,
                            results = emptyList(),
                            errorMessage = err.localizedMessage ?: "Search failed"
                        )
                    }
                }
            )
        }
    }

    /** Fetches full tracklist, cover art, and pressing metadata for [candidate] into [CatalogSearchUiState.resolvedDraft]. */
    fun selectCandidate(candidate: ReleaseSearchCandidate) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDetails = true, errorMessage = null) }
            val result = repository.fetchCandidateDetails(
                candidate = candidate,
                fallbackBarcode = candidate.barcode.orEmpty()
            )
            result.fold(
                onSuccess = { details ->
                    _uiState.update { it.copy(isLoadingDetails = false, resolvedDraft = details) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingDetails = false,
                            errorMessage = err.localizedMessage ?: "Unable to fetch release details"
                        )
                    }
                }
            )
        }
    }

    /** Clears [CatalogSearchUiState.resolvedDraft] after [CatalogSearchScreen] handles navigation. */
    fun consumeResolvedDraft() {
        _uiState.update { it.copy(resolvedDraft = null) }
    }

    companion object {
        /** Creates a [ViewModelProvider.Factory] injecting [repository]. */
        fun factory(repository: CdRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CatalogSearchViewModel(repository) as T
                }
            }
    }
}
