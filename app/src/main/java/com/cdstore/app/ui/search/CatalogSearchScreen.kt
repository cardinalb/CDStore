// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.ui.scanner.ReleaseCandidateCard

/**
 * Remote catalog search screen for locating CD pressings on MusicBrainz and Discogs by artist/title
 * or spine catalog number. Supports client-side country and decade refinement chips on returned
 * candidates and highlights pressings whose MusicBrainz Release ID is already owned locally.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogSearchScreen(
    viewModel: CatalogSearchViewModel,
    onNavigateBack: () -> Unit,
    onDraftReady: (CdLookupDetails) -> Unit,
    onAddManual: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Consume the one-shot draft before navigating so returning to this screen does not re-trigger it.
    LaunchedEffect(uiState.resolvedDraft) {
        val draft = uiState.resolvedDraft ?: return@LaunchedEffect
        viewModel.consumeResolvedDraft()
        onDraftReady(draft)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Search Catalog") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
                    .padding(horizontal = 16.dp)
            ) {
                // --- Search Query Form ---
                Text(
                    text = "Search MusicBrainz & Discogs by artist/title, or enter a spine catalog # (e.g., EK 38112) to pinpoint an exact pressing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = uiState.artistQuery,
                    onValueChange = viewModel::updateArtist,
                    label = { Text("Artist") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = uiState.titleQuery,
                    onValueChange = viewModel::updateTitle,
                    label = { Text("Album Title") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = uiState.catalogNumberQuery,
                    onValueChange = viewModel::updateCatalogNumber,
                    label = { Text("Catalog # (optional — leave artist & title blank to search by cat#)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { viewModel.search() }),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = viewModel::search,
                    enabled = !uiState.isSearching && !uiState.isLoadingDetails,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Search Catalog")
                }

                if (uiState.errorMessage != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = uiState.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                // --- Post-Search Country & Decade Filter Chips ---
                // Only render refinement chips when multiple pressings span >1 country or decade.
                if (uiState.results.size > 1 &&
                    (uiState.availableCountries.size > 1 || uiState.availableDecades.size > 1)
                ) {
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(uiState.availableCountries) { country ->
                            FilterChip(
                                selected = uiState.selectedCountry == country,
                                onClick = { viewModel.toggleCountryFilter(country) },
                                label = { Text(country) }
                            )
                        }
                        items(uiState.availableDecades) { decade ->
                            FilterChip(
                                selected = uiState.selectedDecade == decade,
                                onClick = { viewModel.toggleDecadeFilter(decade) },
                                label = { Text("${decade}s") }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // --- Search Results & Status States ---
                when {
                    uiState.isSearching || uiState.isLoadingDetails -> {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = if (uiState.isLoadingDetails) {
                                        "Fetching tracklist & cover art..."
                                    } else {
                                        "Searching catalog..."
                                    },
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                    uiState.hasSearched && uiState.filteredResults.isEmpty() && uiState.errorMessage == null -> {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = if (uiState.results.isNotEmpty()) {
                                    "No pressings match the selected country/decade filter."
                                } else {
                                    "No matching releases found."
                                },
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedButton(onClick = onAddManual) {
                                Text("Add CD Manually Instead")
                            }
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(uiState.filteredResults, key = { it.mbid }) { candidate ->
                                ReleaseCandidateCard(
                                    candidate = candidate,
                                    isAlreadyOwned = candidate.mbid in uiState.ownedMbids,
                                    onClick = { viewModel.selectCandidate(candidate) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
