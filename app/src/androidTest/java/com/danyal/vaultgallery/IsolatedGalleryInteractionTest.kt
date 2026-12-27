package com.danyal.vaultgallery

import android.content.Intent
import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.danyal.vaultgallery.security.SecureVault
import com.danyal.vaultgallery.security.SecureAccessSession
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

class IsolatedGalleryInteractionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private fun text(label: String) = checkNotNull(device.wait(Until.findObject(By.text(label)), 7000)) { "Missing text: $label" }
    private fun icon(label: String) = checkNotNull(device.wait(Until.findObject(By.desc(label)), 7000)) { "Missing icon: $label" }
    private fun clickText(label: String) {
        repeat(3) { attempt ->
            try {
                text(label).click()
                return
            } catch (stale: StaleObjectException) {
                if (attempt == 2) throw stale
                device.waitForIdle()
            }
        }
    }
    private fun clickIcon(label: String) {
        repeat(3) { attempt ->
            try {
                icon(label).click()
                return
            } catch (stale: StaleObjectException) {
                if (attempt == 2) throw stale
                device.waitForIdle()
            }
        }
    }
    private fun revealMutedVideoControl() {
        if (!device.wait(Until.hasObject(By.desc("Off, toggle sound")), 1200)) {
            device.click(device.displayWidth / 2, device.displayHeight / 2)
        }
        icon("Off, toggle sound")
    }

    private fun grantQaMediaPermissions() {
        if (android.os.Build.VERSION.SDK_INT < 23) return
        val automation = instrumentation.uiAutomation
        listOf(
            android.Manifest.permission.READ_MEDIA_IMAGES,
            android.Manifest.permission.READ_MEDIA_VIDEO,
        ).forEach { automation.grantRuntimePermission(context.packageName, it) }
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            automation.grantRuntimePermission(context.packageName, android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }
    }

    private fun longDrag(first: android.graphics.Rect, second: android.graphics.Rect) {
        val automation = instrumentation.uiAutomation
        val downTime = android.os.SystemClock.uptimeMillis()
        fun touch(action: Int, x: Float, y: Float) {
            val event = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, x, y, 0)
            try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        touch(android.view.MotionEvent.ACTION_DOWN, first.exactCenterX(), first.exactCenterY())
        try {
            Thread.sleep(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 250)
            for (step in 1..12) {
                val fraction = step / 12f
                touch(android.view.MotionEvent.ACTION_MOVE,
                    first.exactCenterX() + (second.exactCenterX() - first.exactCenterX()) * fraction,
                    first.exactCenterY() + (second.exactCenterY() - first.exactCenterY()) * fraction)
                Thread.sleep(16)
            }
        } finally {
            touch(android.view.MotionEvent.ACTION_UP, second.exactCenterX(), second.exactCenterY())
        }
    }

    @Test fun messagingAlbumCacheTracksBothSources() {
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa")
        for (source in MessagingSource.entries) {
            val path = when (source) {
                MessagingSource.WHATSAPP -> "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"
                MessagingSource.WHATSAPP_BUSINESS -> "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images/"
            }
            val item = com.danyal.vaultgallery.data.GalleryMedia(
                id = 123L, uri = android.net.Uri.parse("content://qa/123"), name = "sample.jpg",
                mimeType = "image/jpeg", kind = com.danyal.vaultgallery.data.MediaKind.IMAGE,
                width = 10, height = 10, durationMs = 0, sizeBytes = 100, dateTakenMs = 10,
                bucketId = 1, bucketName = "WhatsApp Images", isFavourite = false, relativePath = path,
            )
            val album = com.danyal.vaultgallery.data.GalleryAlbum(
                -123, "Contact", item, 1, emptySet(), setOf(item.id), listOf(item), source.albumKind,
            )
            val signature = checkNotNull(MessagingAlbumRefresh.signature(context, source, listOf(item)))
            MessagingAlbumRefresh.save(context, MessagingCatalog(source, listOf(album), true, 10, 0), signature)
            val restored = checkNotNull(MessagingAlbumRefresh.load(context, source, listOf(item)))
            check(restored.albums.single().orderedMedia!!.single().id == item.id)
            check(MessagingAlbumRefresh.load(context, source, listOf(item, item.copy(id = 124))) == null)
        }
    }

    private fun openTestAlbums() {
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa")
        val vault = SecureVault(context)
        val pin = "4826"
        val key = if (vault.isConfigured()) vault.unlock(pin.toCharArray()) else vault.setup(pin.toCharArray())
        // Only in the disposable QA package: keep SystemUI from intercepting PIN entry.
        if (vault.isBiometricEnabled()) vault.disableBiometric()
        val file = File.createTempFile("qa-", ".media", context.cacheDir)
        try {
            if (vault.list(key).isEmpty()) {
                val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
                repeat(4) { index ->
                    bitmap.eraseColor(android.graphics.Color.rgb(40 * index, 100, 184))
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    vault.importGeneratedFile(key, file, "Sample-$index.png", "image/png", "QA photos", 320, 240)
                }
                bitmap.recycle()
                instrumentation.context.assets.open("editor-audit-video.mp4").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                vault.importGeneratedFile(key, file, "Sample.mp4", "video/mp4", "QA video", 640, 360, 6000)
            }
            val video = vault.list(key).single { it.name == "Sample.mp4" && it.albumName == "QA video" }
            val original = instrumentation.context.assets.open("editor-audit-video.mp4").use { it.readBytes() }
            for (position in listOf(0, original.size - 1024, 1048550, 4096)) {
                val bytes = ByteArray(1024)
                val read = vault.readAt(key, video, position.toLong(), bytes.size, bytes)
                check(read > 0 && bytes.copyOf(read).contentEquals(original.copyOfRange(position, position + read))) {
                    "Video read mismatch at $position (returned $read)"
                }
            }
            checkNotNull(vault.loadOrCreateThumbnail(key, video)) { "Could not decode test video" }.recycle()
            checkNotNull(vault.loadOrCreateVideoContactSheet(key, video)) { "Could not decode contact sheet" }.recycle()
        } finally {
            vault.closeMetadata()
            key.fill(0)
            file.delete()
        }
        context.startActivity(Intent(context, SecureGalleryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        text("Unlock Secure Gallery")
        val field = device.wait(Until.findObject(By.pkg(context.packageName).clazz(EditText::class.java)), 8000)
        checkNotNull(field) { "Expected QA PIN input; foreground package: ${device.currentPackageName}" }.text = pin
        text("Albums").click()
        icon("Album options")
    }

    @Test fun ownerAssistedBiometricUnlock() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ownerPresent") == "true")
        openTestAlbums()
        text("Menu").click()
        text("Settings").click()
        text("Biometric unlock").click()
        val vault = SecureVault(context)
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + 90000
            while (!vault.isBiometricEnabled() && android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(250)
            }
            check(vault.isBiometricEnabled()) { "Enrollment did not complete" }
            device.waitForIdle()
            device.pressBack()
            text("Menu").click()
            icon("Lock now").click()
            check(device.wait(Until.hasObject(By.pkg(context.packageName).text("Albums")), 90000)) {
                "Biometric authentication did not reopen the gallery"
            }
            text("Albums").click()
            text("QA photos")
            text("Menu").click()
            icon("Lock now").click()
        } finally {
            vault.closeMetadata()
        }
    }

    @Test fun secureGesturesAndSettings() {
        openTestAlbums()
        text("QA photos").click()
        val tile = icon("Sample-2.png")
        tile.longClick()
        text("1 selected")
        icon("Sample-1.png").click()
        text("2 selected")
        device.pressBack()
        icon("More options")
        icon("Sample-2.png").click()
        icon("Edit")
        device.waitForIdle()
        val x = device.displayWidth
        val y = device.displayHeight
        device.swipe(x * 4 / 5, y / 2, x / 5, y / 2, 30)
        device.waitForIdle()
        device.swipe(x / 2, y * 3 / 5, x / 2, y / 4, 30)
        text("Sample-1.png")
        device.pressBack()
        icon("Edit")
        device.pressBack()
        icon("More options")
        device.pressBack()
        text("Secure albums")
        text("Menu").click()
        text("Settings").click()
        text("Auto-lock").click()
        text("30 seconds").click()
        text("30 seconds")
        text("Auto-lock").click()
        text("Immediately").click()
        text("Immediately")
        text("Unlock method").click()
        text("PIN only").click()
        text("PIN only")
        text("Unlock method").click()
        text("Biometric or PIN").click()
        text("Biometric or PIN")
        device.pressHome()
        device.waitForIdle()
        context.startActivity(Intent(context, SecureGalleryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        text("Unlock Secure Gallery")
        check(!device.hasObject(By.text("QA photos")))
    }

    @Test fun secureEditors() {
        openTestAlbums()
        text("QA video").click()
        icon("Sample.mp4").click()
        icon("Video timeline")
        device.waitForIdle()
        val timeline = icon("Video timeline")
        val before = timeline.visibleBounds
        check(device.swipe(before.centerX(), before.centerY(), before.centerX(), before.centerY(), 180))
        // The same lazy item changes width and label without changing accessibility node ID.
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        val frames = device.wait(Until.findObject(By.descContains("Video frames")), 7000)
        check(frames != null && frames.visibleBounds.width() > before.width()) {
            "Expected expanded frames after long press at $before; " +
                "timeline visible: ${device.hasObject(By.desc("Video timeline"))}, " +
                "editor button visible: ${device.hasObject(By.desc("Edit"))}"
        }
        icon("Edit").click()
        text("Save copy")
        device.pressBack()
        icon("Edit")
        device.pressBack()
        icon("Sample.mp4")
        device.pressBack()
        text("QA photos").click()
        icon("Sample-1.png").click()
        icon("Edit").click()
        text("Save copy")
        icon("Crop").click()
        text("Drag corners or move inside the frame")
        device.pressBack()
        text("Save copy")
        device.pressBack()
        icon("Edit")
    }

    @Test fun volumeUpUnmutesAndLaunchReturnsToAlbumRoot() {
        openTestAlbums()
        text("QA video").click()
        icon("Sample.mp4").click()
        revealMutedVideoControl()
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        val originalVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        try {
            check(device.pressKeyCode(android.view.KeyEvent.KEYCODE_VOLUME_UP))
            icon("On, toggle sound")
        } finally {
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, originalVolume, 0)
        }
        device.pressBack()
        icon("Sample.mp4")
        device.pressBack()
        text("Secure albums")
        text("QA photos").click()
        icon("Sample-1.png")
        device.pressHome()
        device.waitForIdle()
        context.startActivity(Intent(context, SecureGalleryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        text("Unlock Secure Gallery")
        val field = device.wait(Until.findObject(By.pkg(context.packageName).clazz(EditText::class.java)), 8000)
        checkNotNull(field).text = "4826"
        text("Secure albums")
        icon("Album options")
        check(!device.hasObject(By.desc("Sample-1.png"))) { "Restored a nested album instead of Albums" }
    }

    @Test fun publicVolumeAndLaunchRoot() {
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa")
        grantQaMediaPermissions()
        val resolver = context.contentResolver
        context.getSharedPreferences("gallery-settings", 0).edit()
            .putBoolean("essential", false).putString("album_sort", "Name (A to Z)").commit()
        val album = "000 Gallery QA ${android.os.SystemClock.elapsedRealtime()}"
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "QA-playback.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/$album/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        val originalVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        try {
            resolver.openOutputStream(uri, "w")!!.use { output ->
                instrumentation.context.assets.open("editor-audit-video.mp4").use { it.copyTo(output) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val main = Intent(context, MainGalleryActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(main)
            text("Albums").click()
            text("View all").click()
            text("All albums")
            repeat(40) {
                if (!device.hasObject(By.text(album))) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                        device.displayWidth / 2, device.displayHeight / 4, 15)
                    device.waitForIdle()
                }
            }
            clickText(album)
            clickIcon("QA-playback.mp4")
            revealMutedVideoControl()
            check(device.pressKeyCode(android.view.KeyEvent.KEYCODE_VOLUME_UP))
            icon("On, toggle sound")
            device.pressBack()
            icon("QA-playback.mp4")
            device.pressHome()
            device.waitForIdle()
            context.startActivity(Intent(main).apply { removeFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK) })
            text("All albums")
        } finally {
            audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, originalVolume, 0)
            resolver.delete(uri, null, null)
        }
    }

    @Test fun publicSlideSelectAndTapToDeselect() {
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa")
        grantQaMediaPermissions()
        val resolver = context.contentResolver
        val album = "000 Selection QA ${android.os.SystemClock.elapsedRealtime()}"
        val uris = mutableListOf<android.net.Uri>()
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            repeat(6) { index ->
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "QA-select-$index.png")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$album/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
                uris.add(uri)
                bitmap.eraseColor(android.graphics.Color.rgb(index * 35, 90, 160))
                resolver.openOutputStream(uri, "w")!!.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            context.getSharedPreferences("gallery-settings", 0).edit()
                .putBoolean("essential", false).putString("album_sort", "Name (A to Z)").putInt("grid_columns", 4).commit()
            val main = Intent(context, MainGalleryActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(main)
            text("Albums").click()
            text("View all").click()
            text("All albums")
            repeat(40) {
                if (!device.hasObject(By.text(album))) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                        device.displayWidth / 2, device.displayHeight / 4, 15)
                    device.waitForIdle()
                }
            }
            text(album).click()
            val tiles = (0 until 6).map { icon("QA-select-$it.png") }
                .sortedWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))
            val first = tiles[0].visibleBounds
            val second = tiles[1].visibleBounds
            longDrag(first, second)
            text("2 selected")
            longDrag(tiles[1].visibleBounds, tiles[0].visibleBounds)
            icon("More options")
            longDrag(tiles[0].visibleBounds, tiles[1].visibleBounds)
            text("2 selected")
            tiles[1].click()
            text("1 selected")
            tiles[0].click()
            icon("More options")
        } finally {
            bitmap.recycle()
            uris.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun secureSlideSelectAndTapToDeselect() {
        openTestAlbums()
        text("QA photos").click()
        val tiles = (0 until 4).map { icon("Sample-$it.png") }
            .sortedWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))
        longDrag(tiles[0].visibleBounds, tiles[1].visibleBounds)
        text("2 selected")
        longDrag(tiles[1].visibleBounds, tiles[0].visibleBounds)
        icon("Search secure media")
        longDrag(tiles[0].visibleBounds, tiles[1].visibleBounds)
        text("2 selected")
        tiles[1].click()
        text("1 selected")
        tiles[0].click()
        icon("Search secure media")
    }


    @Test fun limitedPlaybackAfterBackgroundLock() {
        openTestAlbums()
        val vault = SecureVault(context)
        val key = vault.unlock("4826".toCharArray())
        try {
            val video = vault.list(key).single { it.albumName == "QA video" }
            val uri = SecureAccessSession.grant(context, context.packageName, video, vault.playbackKey(key, video), 60000)
            check(SecureAccessSession.playbackFor(uri, "not.the.recipient") == null)
            check(SecureAccessSession.playbackFor(uri.buildUpon().clearQuery().build(), context.packageName) == null)
            device.pressHome()
            device.waitForIdle()
            check(!SecureAccessSession.isActive())
            val original = instrumentation.context.assets.open("editor-audit-video.mp4").use { it.readBytes() }
            check(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.contentEquals(original))
            SecureAccessSession.clear()
            check(SecureAccessSession.playbackFor(uri, context.packageName) == null)
            val expired = SecureAccessSession.grant(context, context.packageName, video, vault.playbackKey(key, video), 1)
            Thread.sleep(10)
            check(SecureAccessSession.playbackFor(expired, context.packageName) == null)
        } finally {
            key.fill(0)
            vault.closeMetadata()
            SecureAccessSession.clear()
        }
    }

    @Test fun secureTransferRoundTrip() {
        openTestAlbums()
        val vault = SecureVault(context)
        val key = vault.unlock("4826".toCharArray())
        try {
            val source = vault.list(key).single { it.albumName == "QA video" }
            vault.copyToAlbum(key, listOf(source), "Transfer fixture")
            val copy = vault.list(key).single { it.albumName == "Transfer fixture" }
            check(source.id != copy.id)
            try {
                vault.moveToAlbum(key, listOf(copy), "Moved fixture")
                val moved = vault.list(key).single { it.id == copy.id }
                check(moved.albumName == "Moved fixture")
                vault.moveToTrash(key, moved)
                check(vault.list(key).none { it.id == moved.id })
                vault.restore(key, moved)
                val restored = vault.list(key).single { it.id == moved.id }
                val actual = ByteArray(restored.sizeBytes.toInt())
                var offset = 0
                while (offset < actual.size) {
                    val block = ByteArray(512 * 1024)
                    val count = vault.readAt(key, restored, offset.toLong(), block.size, block)
                    check(count > 0)
                    block.copyInto(actual, offset, 0, count)
                    offset += count
                }
                check(instrumentation.context.assets.open("editor-audit-video.mp4").use { it.readBytes() }.contentEquals(actual))
            } finally {
                vault.delete(key, copy)
            }
            check(vault.list(key).any { it.id == source.id })
        } finally {
            key.fill(0)
            vault.closeMetadata()
        }
    }

    @Test fun secureRoutes() {
        openTestAlbums()
        icon("Search secure albums").click()
        text("Search albums")
        icon("Album options").click()
        text("Select albums").click()
        text("0 selected")
        check(device.wait(Until.gone(By.text("Search albums")), 3000))
        text("QA photos").click()
        text("1 selected")
        text("Cancel").click()
        text("Search albums")
        icon("Search secure albums").click()
        icon("Album options")
        text("QA photos").click()
        icon("Search secure media").click()
        text("Search names and albums")
        icon("More options").click()
        text("Select").click()
        text("Select items")
        check(device.wait(Until.gone(By.text("Search names and albums")), 3000))
        text("Cancel").click()
        text("Search names and albums")
        icon("Search secure media").click()
        icon("More options").click()
        text("Start slideshow").click()
        icon("Close slideshow")
        device.pressBack()
        icon("Sample-0.png").click()
        for (action in listOf("Copy", "Move")) {
            icon("More options").click()
            text("$action to Gallery").click()
            text("$action to album")
            device.waitForIdle()
            text("Cancel").click()
            icon("Edit")
        }
        icon("Add to favourites").click()
        icon("Remove from favourites").click()
        icon("Add to favourites")
        icon("Share").click()
        text("Share decrypted copy?")
        text("Cancel").click()
        icon("Move to Secure recycle bin").click()
        text("Move to recycle bin?")
        text("Cancel").click()
        icon("More options").click()
        text("Details").click()
        text("Sample-0.png")
        device.pressBack()
        icon("Edit")
        device.pressBack()
        icon("Sample-0.png")
        icon("More options")
        device.pressBack()
        text("Secure albums")
        text("Menu").click()
        text("Settings").click()
        text("Secure settings")
        repeat(6) {
            if (!device.hasObject(By.text("Transfer history"))) {
                val list = checkNotNull(device.findObject(By.scrollable(true)))
                list.scroll(androidx.test.uiautomator.Direction.DOWN, .7f)
            }
        }
        text("Transfer history").click()
        icon("Back")
        device.pressBack()
        text("Secure settings")
        device.pressBack()
        text("Menu").click()
        icon("Lock now").click()
        text("Unlock Secure Gallery")
    }
}
