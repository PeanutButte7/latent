package dev.rangefinder.ui.common

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * For segmented list items on a page of `surface`: a step lighter than the page. Material's own are the other way
 * round, dark items on a lighter page, and the page is the same near-black everywhere in the app.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun groupedListColors(): ListItemColors =
    ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
