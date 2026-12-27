package com.danyal.vaultgallery.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaStoreRepository(private val context: Context) {
    /** Null means a complete, reliable provider revision could not be obtained. */
    suspend fun visibleLibraryRevision(): Map<String, Pair<String, Long>>? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 30 || !hasFullAccess()) return@withContext null
        try {
            val volumes = MediaStore.getExternalVolumeNames(context)
            if (volumes.isEmpty()) null else volumes.associateWith { volume ->
                MediaStore.getVersion(context, volume) to MediaStore.getGeneration(context, volume)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun hasFullAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO).all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        } else hasAnyAccess()

    fun hasAnyAccess(): Boolean {
        return when {
            Build.VERSION.SDK_INT >= 34 -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            ).any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
            Build.VERSION.SDK_INT >= 33 -> listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
            ).any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
            else -> ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    suspend fun loadMedia(): List<GalleryMedia> = loadCollection(trashed = false)

    suspend fun loadTrash(): List<GalleryMedia> =
        if (Build.VERSION.SDK_INT >= 30) loadCollection(trashed = true) else emptyList()

    private suspend fun loadCollection(trashed: Boolean): List<GalleryMedia> = withContext(Dispatchers.IO) {
        if (!hasAnyAccess()) return@withContext emptyList()
        buildList {
            addAll(queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaKind.IMAGE, trashed))
            addAll(queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaKind.VIDEO, trashed))
        }.sortedWith(compareByDescending<GalleryMedia> { it.dateTakenMs }.thenByDescending { it.id })
    }

    private fun queryCollection(collection: Uri, kind: MediaKind, trashed: Boolean): List<GalleryMedia> {
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.WIDTH)
            add(MediaStore.MediaColumns.HEIGHT)
            add(MediaStore.Video.VideoColumns.DURATION)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.Images.ImageColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.Images.ImageColumns.BUCKET_ID)
            add(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= 29) add(MediaStore.MediaColumns.RELATIVE_PATH)
            if (Build.VERSION.SDK_INT >= 30) {
                add(MediaStore.MediaColumns.IS_FAVORITE)
                add(MediaStore.MediaColumns.IS_TRASHED)
            }
        }.toTypedArray()
        val cursorResult = if (Build.VERSION.SDK_INT >= 30) {
            context.contentResolver.query(
                collection,
                projection,
                Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
                },
                null,
            )
        } else {
            context.contentResolver.query(collection, projection, null, null, null)
        }
        val result = ArrayList<GalleryMedia>()
        checkNotNull(cursorResult) { "Android could not read the media library" }.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val widthColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val heightColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION)
            val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val takenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.ImageColumns.DATE_TAKEN)
            val addedColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val bucketIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.ImageColumns.BUCKET_ID)
            val bucketNameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
            val relativePathColumn = if (Build.VERSION.SDK_INT >= 29) cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) else -1
            val favouriteColumn = if (Build.VERSION.SDK_INT >= 30) cursor.getColumnIndex(MediaStore.MediaColumns.IS_FAVORITE) else -1
            val trashedColumn = if (Build.VERSION.SDK_INT >= 30) cursor.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED) else -1
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val taken = cursor.getLong(takenColumn).takeIf { it > 0 } ?: cursor.getLong(addedColumn) * 1000L
                result += GalleryMedia(
                    id = if (kind == MediaKind.VIDEO) -id else id,
                    uri = ContentUris.withAppendedId(collection, id),
                    name = cursor.getString(nameColumn).orEmpty().ifBlank { "Untitled" },
                    mimeType = cursor.getString(mimeColumn).orEmpty(),
                    kind = kind,
                    width = cursor.getInt(widthColumn),
                    height = cursor.getInt(heightColumn),
                    durationMs = cursor.getLong(durationColumn),
                    sizeBytes = cursor.getLong(sizeColumn),
                    dateTakenMs = taken,
                    bucketId = cursor.getLong(bucketIdColumn),
                    bucketName = cursor.getString(bucketNameColumn).orEmpty().ifBlank { "Pictures" },
                    isFavourite = favouriteColumn >= 0 && cursor.getInt(favouriteColumn) == 1,
                    isTrashed = trashedColumn >= 0 && cursor.getInt(trashedColumn) == 1,
                    relativePath = if (relativePathColumn >= 0) cursor.getString(relativePathColumn).orEmpty() else "",
                )
            }
        }
        return result
    }

    fun albums(media: List<GalleryMedia>, mergeMatchingNames: Boolean = false): List<GalleryAlbum> {
        val physical = media
            .groupBy { it.bucketId to it.bucketName }
            .mapNotNull { (key, items) ->
                items.firstOrNull()?.let { GalleryAlbum(key.first, key.second, it, items.size) }
            }
        val albums = if (!mergeMatchingNames) physical else physical
            .groupBy { it.name.trim().lowercase() }
            .mapNotNull { (_, sources) ->
                val cover = sources.maxByOrNull { it.cover.dateTakenMs } ?: return@mapNotNull null
                cover.copy(
                    count = sources.sumOf { it.count },
                    bucketIds = sources.flatMapTo(LinkedHashSet()) { it.bucketIds },
                )
            }
        return albums.sortedWith(compareByDescending<GalleryAlbum> { it.count }.thenBy { it.name.lowercase() })
    }
}
