package com.comst19.dambom.feature.library

import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentSet

internal data class LibrarySelectionState(
    val isActive: Boolean = false,
    val selectedIds: PersistentSet<String> = persistentSetOf(),
) {
    fun toggle(id: String): LibrarySelectionState =
        copy(
            isActive = true,
            selectedIds = if (id in selectedIds) selectedIds.removing(id) else selectedIds.adding(id),
        )

    fun selectAll(ids: Collection<String>): LibrarySelectionState =
        copy(
            isActive = true,
            selectedIds = ids.toPersistentSet(),
        )

    fun clear(): LibrarySelectionState = LibrarySelectionState()

    fun removeProcessed(id: String): LibrarySelectionState {
        val remaining = selectedIds.removing(id)
        return LibrarySelectionState(isActive = remaining.isNotEmpty(), selectedIds = remaining)
    }
}
