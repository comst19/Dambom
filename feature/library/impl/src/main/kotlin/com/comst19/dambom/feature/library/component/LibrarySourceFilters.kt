package com.comst19.dambom.feature.library.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.feature.library.R
import com.comst19.dambom.feature.library.contract.LibrarySourceFilter

@Composable
@Suppress("LongParameterList")
internal fun LibrarySourceFilters(
    selected: LibrarySourceFilter,
    onSelected: (LibrarySourceFilter) -> Unit,
    favoritesOnly: Boolean,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    tagControls: @Composable () -> Unit = {},
    recentlyPlayedOnly: Boolean = false,
    onRecentlyPlayedOnlyChange: (Boolean) -> Unit = {},
    watchedOnly: Boolean = false,
    onWatchedOnlyChange: (Boolean) -> Unit = {},
    sort: LibrarySort = LibrarySort.RECENT,
    onSortChange: (LibrarySort) -> Unit = {},
) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SortMenuChip(sort, enabled = !recentlyPlayedOnly, onSortChange = onSortChange)
        SourceChips(selected, onSelected)
        FavoritesFilterButton(favoritesOnly, onFavoritesOnlyChange)
        FilterChip(
            selected = recentlyPlayedOnly,
            onClick = { onRecentlyPlayedOnlyChange(!recentlyPlayedOnly) },
            label = { Text(stringResource(R.string.library_recently_played)) },
        )
        FilterChip(
            selected = watchedOnly,
            onClick = { onWatchedOnlyChange(!watchedOnly) },
            label = { Text(stringResource(R.string.library_watched)) },
        )
        tagControls()
    }
}

@Composable
private fun SortMenuChip(
    sort: LibrarySort,
    enabled: Boolean,
    onSortChange: (LibrarySort) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { expanded = true },
            enabled = enabled,
            label = { Text(stringResource(sort.labelRes)) },
            leadingIcon = {
                Icon(
                    Icons.AutoMirrored.Outlined.Sort,
                    contentDescription = stringResource(R.string.library_sort),
                    modifier = Modifier.size(16.dp),
                )
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            LibrarySort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.labelRes)) },
                    onClick = {
                        expanded = false
                        onSortChange(option)
                    },
                    modifier = Modifier.semantics { selected = option == sort },
                    trailingIcon =
                        if (option == sort) {
                            { Icon(Icons.Outlined.Check, contentDescription = null) }
                        } else {
                            null
                        },
                )
            }
        }
    }
}

private val LibrarySort.labelRes: Int
    get() =
        when (this) {
            LibrarySort.RECENT -> R.string.library_sort_recent
            LibrarySort.LARGEST -> R.string.library_sort_largest
            LibrarySort.NAME -> R.string.library_sort_name
        }

@Composable
private fun SourceChips(
    selected: LibrarySourceFilter,
    onSelected: (LibrarySourceFilter) -> Unit,
) {
    LibrarySourceFilter.entries.forEach { filter ->
        FilterChip(
            selected = selected == filter,
            onClick = { onSelected(filter) },
            label = {
                Text(
                    stringResource(
                        when (filter) {
                            LibrarySourceFilter.ALL -> R.string.library_filter_all
                            LibrarySourceFilter.X -> R.string.library_filter_x
                            LibrarySourceFilter.WEB -> R.string.library_filter_web
                        },
                    ),
                )
            },
        )
    }
}

@Composable
private fun FavoritesFilterButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val label =
        stringResource(
            if (checked) R.string.library_favorites_filter_off else R.string.library_favorites_filter_on,
        )
    FilterChip(
        selected = checked,
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier.semantics { contentDescription = label },
        label = { Text(stringResource(R.string.library_favorites)) },
        leadingIcon = {
            Icon(
                if (checked) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        },
        colors =
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
    )
}
