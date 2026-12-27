package com.danyal.vaultgallery

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.min

@RunWith(AndroidJUnit4::class)
class PhotoCropUiInstrumentedTest {
    @Test
    fun publicPhotoCropDragProducesSavedSquareCopyAndKeepsOriginal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(context.packageName == "com.danyal.vaultgallery.debug.qa")
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.READ_MEDIA_IMAGES)
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.READ_MEDIA_VIDEO)
        }

        val resolver = context.contentResolver
        val token = android.os.SystemClock.elapsedRealtime()
        val album = "000 Crop UI QA $token"
        val baseName = "Crop_UI_QA_$token"
        val sourceName = "$baseName.jpg"
        val relativePath = "Pictures/$album/"
        val sourceUri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, sourceName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        var bitmap: Bitmap? = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        var editedUri: android.net.Uri? = null
        try {
            val canvas = Canvas(checkNotNull(bitmap))
            listOf(
                0f to android.graphics.Color.RED,
                1f to android.graphics.Color.GREEN,
                2f to android.graphics.Color.BLUE,
                3f to android.graphics.Color.YELLOW,
            ).forEach { (quadrant, color) ->
                val column = quadrant.toInt() % 2
                val row = quadrant.toInt() / 2
                canvas.drawRect(column * 320f, row * 240f, (column + 1) * 320f, (row + 1) * 240f, Paint().apply { this.color = color })
            }
            resolver.openOutputStream(sourceUri, "w")!!.use { output ->
                check(checkNotNull(bitmap).compress(Bitmap.CompressFormat.JPEG, 96, output))
            }
            resolver.update(sourceUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            checkNotNull(bitmap).recycle()
            bitmap = null

            val device = UiDevice.getInstance(instrumentation)
            // Drive the same Gallery viewer that Android's ACTION_VIEW chooser uses, avoiding
            // a brittle dependency on where a synthetic album lands in the scrolling album grid.
            val view = android.content.Intent(context, MainGalleryActivity::class.java)
                .setAction(android.content.Intent.ACTION_VIEW)
                .setDataAndType(sourceUri, "image/jpeg")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(view)
            val editAction = device.wait(Until.findObject(By.desc("Edit")), 7_000)
            if (editAction == null) {
                val hierarchy = ByteArrayOutputStream().also(device::dumpWindowHierarchy).toString(Charsets.UTF_8.name())
                val labels = hierarchy.lineSequence().filter { line ->
                    line.contains("text=\"") || line.contains("content-desc=\"")
                }.joinToString("\n").take(8_000)
                error("Edit action missing in ${device.currentPackageName}; visible labels: $labels")
            }
            editAction.click()
            checkNotNull(device.wait(Until.findObject(By.desc("Crop")), 7_000)) { "Crop action missing" }.click()
            checkNotNull(device.wait(Until.findObject(By.desc("Crop canvas")), 7_000)) { "Crop canvas missing" }

            checkNotNull(device.wait(Until.findObject(By.text("1:1")), 7_000)) { "Square crop ratio missing" }.click()
            device.waitForIdle()
            val cropCanvas = checkNotNull(device.wait(Until.findObject(By.desc("Crop canvas")), 7_000))
            val bounds = cropCanvas.visibleBounds
            val scale = min(bounds.width().toFloat() / 640f, bounds.height().toFloat() / 480f)
            val fittedWidth = 640f * scale
            val fittedHeight = 480f * scale
            val imageLeft = bounds.left + (bounds.width() - fittedWidth) / 2f
            val imageTop = bounds.top + (bounds.height() - fittedHeight) / 2f
            val initialCropLeft = imageLeft + fittedWidth * .1625f
            val initialCropTop = imageTop + fittedHeight * .05f
            val startX = initialCropLeft.toInt()
            val startY = initialCropTop.toInt()
            val targetX = (initialCropLeft + fittedWidth * .12f).toInt()
            val targetY = (initialCropTop + fittedHeight * .12f).toInt()
            check(device.swipe(startX, startY, targetX, targetY, 24)) { "Crop corner drag was not injected" }

            checkNotNull(device.wait(Until.findObject(By.text("Done")), 7_000)) { "Crop Done action missing" }.click()
            val saveDeadline = android.os.SystemClock.elapsedRealtime() + 7_000
            var saveBounds: android.graphics.Rect? = null
            while (android.os.SystemClock.elapsedRealtime() < saveDeadline) {
                val save = device.findObject(By.text("Save copy"))
                if (save != null && save.isEnabled) {
                    saveBounds = save.visibleBounds
                    break
                }
                Thread.sleep(100)
            }
            if (saveBounds == null) {
                val hierarchy = ByteArrayOutputStream().also(device::dumpWindowHierarchy).toString(Charsets.UTF_8.name())
                val labels = meaningfulUiLabels(hierarchy)
                error("Save copy never became enabled; visible labels: $labels")
            }
            device.click(checkNotNull(saveBounds).centerX(), checkNotNull(saveBounds).centerY())

            val outputDeadline = android.os.SystemClock.elapsedRealtime() + 20_000
            while (editedUri == null && android.os.SystemClock.elapsedRealtime() < outputDeadline) {
                resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                    arrayOf("${baseName}_edited_%"),
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC",
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameColumn)
                        if (name.startsWith("${baseName}_edited_") && name.endsWith(".jpg")) {
                            editedUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idColumn))
                            check(cursor.getString(pathColumn) == relativePath) { "Edited copy landed in ${cursor.getString(pathColumn)}" }
                            break
                        }
                    }
                }
                if (editedUri == null) Thread.sleep(100)
            }
            if (editedUri == null) {
                val hierarchy = ByteArrayOutputStream().also(device::dumpWindowHierarchy).toString(Charsets.UTF_8.name())
                val labels = meaningfulUiLabels(hierarchy)
                error("Save copy did not publish in $relativePath for $baseName; visible labels: $labels")
            }

            fun boundsOf(uri: android.net.Uri): Pair<Int, Int> {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) }
                return options.outWidth to options.outHeight
            }
            val (editedWidth, editedHeight) = boundsOf(checkNotNull(editedUri))
            assertTrue("Expected a square crop, got ${editedWidth}×$editedHeight", kotlin.math.abs(editedWidth - editedHeight) <= 2)
            assertTrue("Drag should reduce the ratio-selected crop, got ${editedWidth}×$editedHeight", editedWidth in 250..400)
            assertTrue("Original changed size", boundsOf(sourceUri) == (640 to 480))
        } finally {
            bitmap?.recycle()
            resolver.delete(sourceUri, null, null)
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf("${baseName}_edited_%"),
                null,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameColumn).startsWith("${baseName}_edited_")) {
                        resolver.delete(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idColumn)), null, null)
                    }
                }
            }
        }
    }

    private fun meaningfulUiLabels(hierarchy: String): String = hierarchy.lineSequence()
        .filter { line ->
            Regex("(?:text|content-desc)=\"[^\"]+\"").containsMatchIn(line) ||
                line.contains("clickable=\"true\"")
        }
        .toList()
        .takeLast(40)
        .joinToString("\n")
        .takeLast(8_000)
}
