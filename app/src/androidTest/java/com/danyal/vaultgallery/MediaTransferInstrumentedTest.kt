package com.danyal.vaultgallery

import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.danyal.vaultgallery.data.GalleryMedia
import com.danyal.vaultgallery.data.MediaKind
import com.danyal.vaultgallery.data.MediaStoreRepository
import com.danyal.vaultgallery.security.SecureStoragePolicy
import com.danyal.vaultgallery.security.SecureVault
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaTransferInstrumentedTest {

    private fun grantQaPermission(permission: String) {
        if (Build.VERSION.SDK_INT >= 23) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, permission)
        }
    }

    /** Invoke twice with -e interruptionStage prepare / verify, restarting the QA process between calls. */
    @Test fun interruptedEncryptedMove() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stage = InstrumentationRegistry.getArguments().getString("interruptionStage")
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa" && stage in listOf("prepare", "verify"))
        val prefs = context.getSharedPreferences("interrupted-qa", 0)
        val vault = SecureVault(context)
        val key = vault.unlock("4826".toCharArray())
        try {
            if (stage == "prepare") {
                check(!prefs.contains("work"))
                val name = "Interrupted_${java.util.UUID.randomUUID()}.png"
                val source = insertTestImage(name, "Pictures/VaultTransferSource/")
                val checksum = context.contentResolver.openInputStream(source)!!.use { it.readBytes() }
                val id = MediaTransferCoordinator.enqueueSecureImport(
                    context, listOf(source), "Interruption QA", true, vault.createTransferSession(key), SecureStoragePolicy.ENCRYPTED,
                )
                TransferControl.setPaused(context, id, true)
                check(prefs.edit().putString("work", id.toString()).putString("name", name)
                    .putString("bytes", android.util.Base64.encodeToString(checksum, android.util.Base64.NO_WRAP))
                    .putInt("pid", android.os.Process.myPid()).commit())
                val notifications = context.getSystemService(android.app.NotificationManager::class.java)
                val deadline = android.os.SystemClock.elapsedRealtime() + 15000
                while (notifications.activeNotifications.none { record ->
                    record.id == (id.hashCode() and Int.MAX_VALUE) && record.notification.actions.orEmpty().any { it.title.toString() == "Resume" }
                }) {
                    check(android.os.SystemClock.elapsedRealtime() < deadline) { "No pause acknowledgement" }
                    Thread.sleep(100)
                }
                check(queryMatching(name) == listOf(source))
            } else {
                check(prefs.getInt("pid", 0) != android.os.Process.myPid())
                val id = java.util.UUID.fromString(prefs.getString("work", null))
                val name = checkNotNull(prefs.getString("name", null))
                check(TransferControl.isPaused(context, id))
                check(queryMatching(name).size == 1 && vault.list(key).none { it.name == name })
                TransferControl.setPaused(context, id, false)
                assertEquals(WorkInfo.State.SUCCEEDED, await(id).state)
                val item = vault.list(key).single { it.name == name }
                val expected = android.util.Base64.decode(prefs.getString("bytes", null), android.util.Base64.NO_WRAP)
                val actual = java.io.ByteArrayOutputStream()
                vault.streamPlain(key, item) { bytes, count -> actual.write(bytes, 0, count) }
                assertArrayEquals(expected, actual.toByteArray())
                check(queryMatching(name).isEmpty())
                vault.delete(key, item)
                check(prefs.edit().clear().commit())
            }
        } finally {
            key.fill(0)
            vault.closeMetadata()
        }
    }

    @Test fun pausedTransferNotificationResumeAndCancel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa")
        if (Build.VERSION.SDK_INT >= 33) grantQaPermission(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        for (cancel in listOf(true, false)) {
            val name = "Pause_${java.util.UUID.randomUUID()}.png"
            val original = insertTestImage(name, "Pictures/VaultTransferSource/")
            val media = GalleryMedia(
                id = original.lastPathSegment!!.toLong(), uri = original, name = name, mimeType = "image/png", kind = MediaKind.IMAGE,
                width = 8, height = 8, durationMs = 0, sizeBytes = 0, dateTakenMs = System.currentTimeMillis(),
                bucketId = 0, bucketName = "VaultTransferSource", isFavourite = false, relativePath = "Pictures/VaultTransferSource/",
            )
            val id = MediaTransferCoordinator.enqueuePublic(context, listOf(media), "VaultPauseTarget", move = true)
            TransferControl.setPaused(context, id, true)
            try {
                val deadline = android.os.SystemClock.elapsedRealtime() + 15000
                while (true) {
                    val actions = manager.activeNotifications.firstOrNull { it.id == (id.hashCode() and Int.MAX_VALUE) }
                        ?.notification?.actions.orEmpty()
                    if (actions.any { it.title.toString() == "Resume" }) {
                        assertEquals("Pictures/VaultTransferSource/", queryPath(original))
                        actions.single { it.title.toString() == if (cancel) "Cancel" else "Resume" }.actionIntent.send()
                        break
                    }
                    check(android.os.SystemClock.elapsedRealtime() < deadline) { "No paused transfer notification" }
                    Thread.sleep(100)
                }
                val result = await(id)
                assertEquals(if (cancel) WorkInfo.State.FAILED else WorkInfo.State.SUCCEEDED, result.state)
                assertEquals(if (cancel) "Pictures/VaultTransferSource/" else "Pictures/VaultPauseTarget/", queryPath(original))
                assertTrue(!TransferControl.isPaused(context, id) && !TransferControl.isCancelled(context, id))
            } finally {
                if (TransferControl.isPaused(context, id)) {
                    TransferControl.setCancelled(context, id)
                    await(id)
                }
                context.contentResolver.delete(original, null, null)
            }
        }
    }

    @Test fun crossGalleryWorkerRoundTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa")
        val vault = SecureVault(context)
        val pin = "4826".toCharArray()
        val key = if (vault.isConfigured()) vault.unlock(pin) else vault.setup(pin)
        val resolver = context.contentResolver
        fun bytes(uri: Uri) = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        try {
            for (policy in SecureStoragePolicy.entries) for (move in listOf(false, true)) {
                val name = "Transfer_${java.util.UUID.randomUUID()}.png"
                val original = insertTestImage(name, "Pictures/VaultTransferSource/")
                try {
                    val expected = bytes(original)
                    val inbound = MediaTransferCoordinator.enqueueSecureImport(
                        context, listOf(original), null, move, vault.createTransferSession(key), policy,
                    )
                    assertEquals(WorkInfo.State.SUCCEEDED, await(inbound).state)
                    val imported = vault.list(key).single { it.name == name }
                    assertEquals("VaultTransferSource", imported.albumName)
                    assertEquals(policy, imported.storagePolicy)
                    assertEquals(!move, original in queryMatching(name))
                    val outbound = MediaTransferCoordinator.enqueueSecureExport(
                        context, listOf(imported.id), if (move) null else "VaultTransferCopy",
                        move, vault.createTransferSession(key),
                    )
                    assertEquals(WorkInfo.State.SUCCEEDED, await(outbound).state)
                    val exported = queryMatching(name).single { it != original }
                    assertEquals(if (move) "Pictures/VaultTransferSource/" else "Pictures/VaultTransferCopy/", queryPath(exported))
                    assertArrayEquals(expected, bytes(exported))
                    if (!move) assertArrayEquals(expected, bytes(original))
                    assertEquals(!move, vault.list(key, includeTrashed = true).any { it.id == imported.id })
                } finally {
                    queryMatching(name).forEach { resolver.delete(it, null, null) }
                    vault.list(key).filter { it.name == name }.forEach { vault.delete(key, it) }
                }
            }
        } finally {
            key.fill(0)
            vault.closeMetadata()
        }
    }

    @Test
    fun recycleBinAndLibraryReturnSeparateMedia() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        grantQaPermission(android.Manifest.permission.READ_MEDIA_IMAGES)
        val resolver = context.contentResolver
        val repository = MediaStoreRepository(context)
        val fixture = insertTestImage("VaultTrash_${System.nanoTime()}.png", "Pictures/VaultTransferSource/")
        try {
            assertTrue(repository.loadMedia().any { it.uri.lastPathSegment == fixture.lastPathSegment && it.kind == MediaKind.IMAGE })
            assertEquals(1, resolver.update(fixture, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_TRASHED, 1)
            }, null, null))
            assertTrue(repository.loadMedia().none { it.uri.lastPathSegment == fixture.lastPathSegment && it.kind == MediaKind.IMAGE })
            assertTrue(repository.loadTrash().any {
                it.uri.lastPathSegment == fixture.lastPathSegment && it.kind == MediaKind.IMAGE && it.isTrashed
            })
        } finally {
            resolver.delete(fixture, null, null)
        }
    }

    @Test
    fun moveKeepsTheOriginalMediaIdentityAndCopyCreatesANewItem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val original = insertTestImage("VaultTransfer_${System.nanoTime()}.png", "Pictures/VaultTransferSource/")
        val created = ArrayList<Uri>().apply { add(original) }
        try {
            fun checksum(uri: Uri): ByteArray = checkNotNull(resolver.openInputStream(uri)).use {
                MessageDigest.getInstance("SHA-256").digest(it.readBytes())
            }
            val originalChecksum = checksum(original)
            val originalId = original.lastPathSegment
            val media = GalleryMedia(
                id = originalId!!.toLong(), uri = original, name = queryName(original), mimeType = "image/png", kind = MediaKind.IMAGE,
                width = 8, height = 8, durationMs = 0, sizeBytes = 0, dateTakenMs = System.currentTimeMillis(),
                bucketId = 0, bucketName = "VaultTransferSource", isFavourite = false, relativePath = "Pictures/VaultTransferSource/",
            )

            val moveId = MediaTransferCoordinator.enqueuePublic(context, listOf(media), "VaultTransferMoved", move = true)
            assertEquals(WorkInfo.State.SUCCEEDED, await(moveId).state)
            assertEquals(originalId, original.lastPathSegment)
            assertEquals("Pictures/VaultTransferMoved/", queryPath(original))
            assertArrayEquals(originalChecksum, checksum(original))

            val before = queryMatching(media.name)
            val copyId = MediaTransferCoordinator.enqueuePublic(context, listOf(media), "DCIM/VaultTransferTest/VaultTransferCopied/", move = false)
            assertEquals(WorkInfo.State.SUCCEEDED, await(copyId).state)
            val after = queryMatching(media.name)
            assertEquals(before.size + 1, after.size)
            val copy = after.firstOrNull { it !in before }
            assertNotNull(copy)
            created += requireNotNull(copy)
            assertEquals("DCIM/VaultTransferTest/VaultTransferCopied/", queryPath(copy))
            assertArrayEquals(originalChecksum, checksum(copy))
            assertArrayEquals(originalChecksum, checksum(original))

            val channel = context.getSystemService(android.app.NotificationManager::class.java).getNotificationChannel("media-transfers")
            assertNotNull(channel)
            assertTrue(channel.name.isNotBlank())
        } finally {
            created.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun insertTestImage(name: String, relativePath: String): Uri {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: error("Could not create transfer test media")
        resolver.openOutputStream(uri, "w")!!.use { output ->
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
            finally { bitmap.recycle() }
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun await(id: java.util.UUID): WorkInfo {
        val manager = WorkManager.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        repeat(120) {
            val info = requireNotNull(manager.getWorkInfoById(id).get(5, TimeUnit.SECONDS))
            if (info.state.isFinished) return info
            Thread.sleep(250)
        }
        error("Transfer did not finish")
    }

    private fun queryName(uri: Uri): String = queryValue(uri, MediaStore.MediaColumns.DISPLAY_NAME)
    private fun queryPath(uri: Uri): String = queryValue(uri, MediaStore.MediaColumns.RELATIVE_PATH)

    private fun queryValue(uri: Uri, column: String): String {
        return InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
            .query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                check(cursor.moveToFirst())
                cursor.getString(0)
            } ?: error("Test media was not found")
    }

    private fun queryMatching(name: String): List<Uri> {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        return resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(name),
            null,
        )?.use { cursor -> buildList { while (cursor.moveToNext()) add(Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0).toString())) } }
            .orEmpty()
    }
}
