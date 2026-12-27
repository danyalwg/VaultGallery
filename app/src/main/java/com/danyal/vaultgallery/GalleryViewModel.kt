package com.danyal.vaultgallery

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.danyal.vaultgallery.data.GalleryMedia
import com.danyal.vaultgallery.data.MediaStoreRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PublicGalleryState(
    val loading: Boolean = true,
    val hasAccess: Boolean = false,
    val media: List<GalleryMedia> = emptyList(),
    val trash: List<GalleryMedia> = emptyList(),
    val trashLoading: Boolean = true,
    val trashError: String? = null,
    val searchIndexRevision: Int = 0,
    val selectedIds: Set<Long> = emptySet(),
    val error: String? = null,
)

class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = MediaStoreRepository(application)
    private val _state = MutableStateFlow(PublicGalleryState())
    val state: StateFlow<PublicGalleryState> = _state.asStateFlow()
    private var refreshJob: Job? = null
    private var indexJob: Job? = null
    private var trashJob: Job? = null
    private var trashRequested = false
    private var lastLibraryRevision: Map<String, Pair<String, Long>>? = null
    private var selectionAvailableIds: Set<Long> = emptySet()

    fun refreshIfChanged() = refresh(checkRevision = true)

    fun refresh() = refresh(checkRevision = false)

    private fun refresh(checkRevision: Boolean) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val hasAccess = repository.hasAnyAccess()
            val fullAccess = hasAccess && repository.hasFullAccess()
            if (!fullAccess) {
                // A partial grant can change without changing the permission bit. Don't briefly
                // show an old snapshot when its access can no longer be established.
                _state.value = _state.value.copy(
                    loading = hasAccess, hasAccess = hasAccess, error = null,
                    media = emptyList(), trash = emptyList(), selectedIds = emptySet(),
                )
                trashJob?.cancel()
                lastLibraryRevision = null
                selectionAvailableIds = emptySet()
            }
            // Sample before the query. A change during the query then forces a refresh on the
            // next resume, even if it happened too late for this snapshot.
            val revision = if (fullAccess) repository.visibleLibraryRevision() else null
            if (checkRevision && revision != null && revision == lastLibraryRevision && _state.value.error == null) return@launch
            val media = try {
                if (hasAccess) repository.loadMedia() else emptyList()
            } catch (cancelled: CancellationException) {
                // A newer refresh superseded this one. Cancellation is normal control flow and
                // must never replace a healthy gallery with an error screen.
                throw cancelled
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    loading = false,
                    hasAccess = hasAccess,
                    error = error.message ?: "Unable to read media",
                )
                return@launch
            }
            val previous = _state.value
            lastLibraryRevision = revision
            selectionAvailableIds = media.mapTo(HashSet()) { it.id }
            _state.value = previous.copy(
                loading = false,
                hasAccess = hasAccess,
                media = media,
                error = null,
                selectedIds = if (previous.selectedIds.isEmpty()) emptySet() else
                    media.mapNotNullTo(HashSet()) { it.id.takeIf(previous.selectedIds::contains) },
            )
            if (trashRequested) refreshTrash()
            if (hasAccess && media.isNotEmpty()) updateSearchIndex(media)
        }
    }

    private fun updateSearchIndex(media: List<GalleryMedia>) {
        indexJob?.cancel()
        indexJob = viewModelScope.launch {
            try {
                val changed = withContext(Dispatchers.IO) {
                    searchIndexWriter.withLock {
                        GallerySearchIndex(getApplication()).use { it.indexMedia(media) }
                    }
                }
                if (changed) _state.value = _state.value.let { it.copy(searchIndexRevision = it.searchIndexRevision + 1) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed optional index must never hide the user's media or crash the gallery.
                Log.w("GalleryViewModel", "Could not refresh the public search index")
            }
        }
    }

    fun refreshTrash() {
        trashRequested = true
        trashJob?.cancel()
        trashJob = viewModelScope.launch {
            _state.value = _state.value.copy(trashLoading = true, trashError = null)
            try {
                val trash = repository.loadTrash()
                _state.value = _state.value.copy(trash = trash, trashLoading = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.value = _state.value.copy(
                    trash = emptyList(), trashLoading = false, trashError = "Could not read the recycle bin.",
                )
            }
        }
    }

    fun toggleSelection(id: Long) {
        val selected = _state.value.selectedIds.toMutableSet()
        if (!selected.add(id)) selected.remove(id)
        _state.value = _state.value.copy(selectedIds = selected)
    }

    fun setSelection(ids: Set<Long>) {
        _state.value = _state.value.copy(selectedIds = ids.intersect(selectionAvailableIds))
    }

    fun selectAll(items: List<GalleryMedia>) {
        _state.value = _state.value.copy(selectedIds = items.mapTo(LinkedHashSet()) { it.id })
    }

    fun clearSelection() {
        _state.value = _state.value.copy(selectedIds = emptySet())
    }

    fun selectedUris(): ArrayList<Uri> = ArrayList(
        _state.value.media.filter { it.id in _state.value.selectedIds }.map { it.uri },
    )

    private companion object {
        val searchIndexWriter = Mutex()
    }
}
