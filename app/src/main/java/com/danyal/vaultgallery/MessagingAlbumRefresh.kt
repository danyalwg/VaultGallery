package com.danyal.vaultgallery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.util.AtomicFile
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.danyal.vaultgallery.data.GalleryAlbum
import com.danyal.vaultgallery.data.GalleryMedia
import com.danyal.vaultgallery.data.MediaStoreRepository
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Rebuildable virtual albums from the existing chat map; original media is never moved. */
internal object MessagingAlbumRefresh {
    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "messaging-albums-periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MessagingAlbumRefreshWorker>(1, TimeUnit.HOURS).build(),
        )
    }

    fun request(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "messaging-albums-refresh", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<MessagingAlbumRefreshWorker>().build(),
        )
    }

    private fun file(context: Context, source: MessagingSource) =
        AtomicFile(File(context.cacheDir, "messaging-albums-${source.storageId}.json"))

    fun signature(context: Context, source: MessagingSource, media: List<GalleryMedia>): String? {
        val index = MessagingAlbumRepository(context).indexFile(source)
        val contacts = if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            runCatching {
                context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                    arrayOf(ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP), null, null,
                    "${ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP} DESC")?.use {
                    if (it.moveToFirst()) it.getLong(0) else 0L
                }
            }.getOrNull() ?: return null
        } else -1L
        val hash = media.asSequence().filter { it.messagingSource() == source }.sortedBy { it.id }
            .fold(1L) { hash, item ->
                var next = 31 * hash + item.id
                next = 31 * next + item.dateTakenMs
                next = 31 * next + item.name.hashCode()
                31 * next + item.relativePath.hashCode()
            }
        return "${index.lastModified()}:${index.length()}:$contacts:${Locale.getDefault().toLanguageTag()}:$hash"
    }

    @Synchronized
    fun load(context: Context, source: MessagingSource, media: List<GalleryMedia>): MessagingCatalog? = runCatching {
        if (!file(context, source).baseFile.isFile) return null
        val signature = signature(context, source, media) ?: return null
        val root = JSONObject(file(context, source).openRead().bufferedReader().use { it.readText() })
        if (root.getString("signature") != signature) return null
        val byId = media.associateBy { it.id }
        val albums = root.getJSONArray("albums")
        val restored = (0 until albums.length()).map { position ->
            val album = albums.getJSONObject(position)
            val entries = album.getJSONArray("items")
            val items = (0 until entries.length()).map { index ->
                val entry = entries.getJSONArray(index)
                val item = byId[entry.getLong(0)] ?: return null
                item.copy(dateTakenMs = entry.getLong(1))
            }
            val id = album.getLong("id")
            val savedCover = context.getSharedPreferences("gallery-settings", 0).getString("album_cover_$id", null)
            val cover = items.firstOrNull { it.uri.toString() == savedCover } ?: items.firstOrNull() ?: return null
            GalleryAlbum(id, album.getString("name"), cover, items.size, bucketIds = emptySet(),
                mediaIds = items.mapTo(LinkedHashSet()) { it.id }, orderedMedia = items,
                kind = source.albumKind, subtitle = album.optString("subtitle").takeIf(String::isNotEmpty))
        }
        MessagingCatalog(source, restored, root.getBoolean("indexed"), root.getLong("timestamp"), root.getInt("unmatched"))
    }.getOrNull()

    @Synchronized
    fun save(context: Context, catalog: MessagingCatalog, signature: String) {
        val albums = JSONArray()
        for (album in catalog.albums) {
            val items = JSONArray()
            for (item in album.orderedMedia.orEmpty()) items.put(JSONArray().put(item.id).put(item.dateTakenMs))
            albums.put(JSONObject().put("id", album.bucketId).put("name", album.name)
                .put("subtitle", album.subtitle.orEmpty()).put("items", items))
        }
        val bytes = JSONObject().put("signature", signature).put("indexed", catalog.indexed)
            .put("timestamp", catalog.backupTimestampMs).put("unmatched", catalog.unmatchedCount)
            .put("albums", albums).toString().toByteArray()
        val atomic = file(context, catalog.source)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }
}

internal class MessagingAlbumRefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val repository = MessagingAlbumRepository(context)
        val sources = MessagingSource.entries.filter {
            context.messagingOrganizationMode(it) == MessagingOrganizationMode.CONVERSATIONS && repository.indexFile(it).isFile
        }
        if (!MediaStoreRepository(context).hasFullAccess() || sources.isEmpty()) return@withContext Result.success()
        try {
            val media = MediaStoreRepository(context).loadMedia()
            val signatures = sources.associateWith { MessagingAlbumRefresh.signature(context, it, media) }
            if (sources.any { MessagingAlbumRefresh.load(context, it, media) == null }) {
                repository.load(media).filter { it.source in sources }.forEach { catalog ->
                    val signature = signatures[catalog.source]
                    if (signature != null && signature == MessagingAlbumRefresh.signature(context, catalog.source, media)) {
                        MessagingAlbumRefresh.save(context, catalog, signature)
                    }
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
