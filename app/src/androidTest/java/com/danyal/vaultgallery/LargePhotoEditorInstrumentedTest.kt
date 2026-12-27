package com.danyal.vaultgallery

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LargePhotoEditorInstrumentedTest {
    @Test
    fun bothEntryPathsDrawAndSaveLargePhotoWithoutChangingOriginal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val base = "VaultLargePhotoTest-${UUID.randomUUID()}"
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val nameColumn = MediaStore.MediaColumns.DISPLAY_NAME
        val width = 8160
        val height = 6144
        val source = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(nameColumn, "$base.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/VaultEditorQa/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        fun copies(): List<Uri> = checkNotNull(resolver.query(
            collection, arrayOf(MediaStore.MediaColumns._ID), "$nameColumn LIKE ?", arrayOf("${base}_edited_%"), null,
        )).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(android.content.ContentUris.withAppendedId(collection, cursor.getLong(0)))
            }
        }
        fun digest(uri: Uri): ByteArray = checkNotNull(resolver.openInputStream(uri)).use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
            digest.digest()
        }
        fun launch(action: String) = context.startActivity(
            Intent(action).setDataAndType(source, "image/jpeg")
                .setClass(context, MainGalleryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
        try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(42, 96, 172))
                checkNotNull(resolver.openOutputStream(source, "w")).use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it))
                }
            } finally {
                bitmap.recycle()
            }
            resolver.update(source, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val original = digest(source)

            launch(Intent.ACTION_VIEW)
            val edit = device.wait(Until.findObject(By.desc("Edit")), 12_000)
            assertNotNull("Viewer did not offer Edit", edit)
            edit.click()
            assertTrue("The large photo editor crashed or failed to draw", device.wait(Until.hasObject(By.desc("Photo preview")), 12_000))
            device.waitForIdle()
            device.pressBack()
            device.waitForIdle()
            assertTrue("Back did not return to the viewer", device.wait(Until.hasObject(By.desc("Edit")), 8_000))
            assertArrayEquals("Leaving the editor changed the original", original, digest(source))

            launch(Intent.ACTION_EDIT)
            assertTrue("Android Edit did not draw the preview", device.wait(Until.hasObject(By.desc("Photo preview")), 12_000))
            val filters = device.wait(Until.findObject(By.desc("Filters")), 8_000)
            assertNotNull(filters)
            filters.click()
            val choice = device.wait(Until.findObject(By.text("Warm")), 8_000)
            assertNotNull("No filter was available to enable Save copy", choice)
            choice.click()
            val saveReady = device.wait(Until.findObject(By.text("Save copy").enabled(true)), 12_000)
            assertNotNull("Save copy did not become enabled", saveReady)
            saveReady.click()
            var output: Uri? = null
            val deadline = android.os.SystemClock.uptimeMillis() + 45_000
            while (output == null && android.os.SystemClock.uptimeMillis() < deadline) {
                output = copies().singleOrNull { uri ->
                    resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use {
                        it.moveToFirst() && it.getInt(0) == 0
                    } == true
                }
                if (output == null) Thread.sleep(200)
            }
            assertNotNull("No finalized edited copy was saved", output)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            checkNotNull(resolver.openInputStream(checkNotNull(output))).use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            assertEquals(width, bounds.outWidth)
            assertEquals(height, bounds.outHeight)
            assertArrayEquals("Save copy changed the original", original, digest(source))
        } finally {
            copies().forEach { resolver.delete(it, null, null) }
            resolver.delete(source, null, null)
        }
    }
}
