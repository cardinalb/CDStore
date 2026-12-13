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
    val availableCountries: List<String>
        get() = results.mapNotNull { it.country?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
            .sorted()

    val availableDecades: List<Int>
        get() = results.mapNotNull { it.releaseYear?.let { y -> (y / 10) * 10 } }
            .distinct()
            .sorted()

    val filteredResults: List<ReleaseSearchCandidate>
        get() = results.filter { candidate ->
            val countryOk = selectedCountry == null ||
                candidate.country.equals(selectedCountry, ignoreCase = true)
            val decadeOk = selectedDecade == null ||
                candidate.releaseYear?.let { (it / 10) * 10 == selectedDecade } == true
            countryOk && decadeOk
        }
}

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

    fun toggleCountryFilter(country: String?) {
        _uiState.update {
            it.copy(selectedCountry = if (it.selectedCountry == country) null else country)
        }
    }

    fun toggleDecadeFilter(decade: Int?) {
        _uiState.update {
            it.copy(selectedDecade = if (it.selectedDecade == decade) null else decade)
        }
    }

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

    fun consumeResolvedDraft() {
        _uiState.update { it.copy(resolvedDraft = null) }
    }

    companion object {
        fun factory(repository: CdRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CatalogSearchViewModel(repository) as T
                }
            }
    }
}
