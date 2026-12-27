package com.danyal.vaultgallery

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeEditorInteractionTest {
    @Test
    fun photoCropProducesEveryIntermediateDragState() {
        var crop = Rect(.1f, .1f, .8f, .8f)
        val frames = buildList {
            repeat(24) {
                crop = updateCropRect(
                    original = crop,
                    drag = CropDrag.MOVE,
                    delta = Offset(2f, 1f),
                    size = IntSize(1_000, 1_000),
                    imageWidth = 1_000,
                    imageHeight = 1_000,
                    lockedRatio = null,
                )
                add(crop)
            }
        }

        assertEquals(24, frames.distinct().size)
        assertNotEquals(frames.first(), frames.last())
        assertTrue(frames.zipWithNext().all { (before, after) -> after.left > before.left && after.top > before.top })
    }

    @Test
    fun lockedPhotoCropCornerRespondsToVerticalOnlyDrag() {
        val initial = Rect(.1625f, .05f, .8375f, .95f)
        val resized = updateCropRect(
            original = initial,
            drag = CropDrag.TOP_LEFT,
            delta = Offset(0f, 20f),
            size = IntSize(1_000, 1_000),
            imageWidth = 640,
            imageHeight = 480,
            lockedRatio = 1f,
        )

        assertTrue("Vertical handle movement should resize the crop", resized.width < initial.width)
        assertEquals("Locked ratio should be preserved", 1f, resized.width * 640f / (resized.height * 480f), .002f)
        assertEquals("Opposite corner should stay anchored", initial.right, resized.right, .0001f)
        assertEquals("Opposite corner should stay anchored", initial.bottom, resized.bottom, .0001f)
    }

    @Test
    fun lockedPhotoCropCornerRespondsToHorizontalOnlyDrag() {
        val initial = Rect(.1625f, .05f, .8375f, .95f)
        val resized = updateCropRect(
            original = initial,
            drag = CropDrag.TOP_LEFT,
            delta = Offset(20f, 0f),
            size = IntSize(1_000, 1_000),
            imageWidth = 640,
            imageHeight = 480,
            lockedRatio = 1f,
        )

        assertTrue("Horizontal handle movement should resize the crop", resized.width < initial.width)
        assertEquals("Locked ratio should be preserved", 1f, resized.width * 640f / (resized.height * 480f), .002f)
        assertEquals("Opposite corner should stay anchored", initial.right, resized.right, .0001f)
        assertEquals("Opposite corner should stay anchored", initial.bottom, resized.bottom, .0001f)
    }

    @Test
    fun videoCropProducesEveryIntermediateHandleState() {
        val initial = VideoCropRect(.1f, .1f, .9f, .9f)
        val frames = (1..30).map { step ->
            resizeVideoCrop(initial, VideoCropHandle.TOP_LEFT, step * .004f, step * .003f)
        }

        assertEquals(30, frames.distinct().size)
        assertTrue(frames.zipWithNext().all { (before, after) -> after.left > before.left && after.top > before.top })
        assertEquals(initial.right, frames.last().right, .0001f)
        assertEquals(initial.bottom, frames.last().bottom, .0001f)
    }

    @Test
    fun collageTransformAccumulatesWithoutReleaseCommit() {
        var placement = CollagePlacement(.2f, .2f, .6f, .6f)
        val frames = buildList {
            repeat(20) {
                placement = transformCollagePlacement(placement, .002f, -.001f, 1.004f, .7f)
                add(placement)
            }
        }

        assertEquals(20, frames.distinct().size)
        assertTrue(frames.last().rotation > frames.first().rotation)
        assertTrue(frames.last().right - frames.last().left > frames.first().right - frames.first().left)
    }
}
