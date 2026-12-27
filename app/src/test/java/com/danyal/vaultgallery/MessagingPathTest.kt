package com.danyal.vaultgallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MessagingPathTest {
    @Test fun matchesBackupAndMediaStorePathsWithoutMixingSources() {
        val mediaStore = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-1.jpg"
        val backup = "Media/WhatsApp Images/IMG-1.jpg"
        assertEquals(normalizedMessagingPath(mediaStore), normalizedMessagingPath("/$backup"))
        assertEquals(normalizedMessagingPath(mediaStore), normalizedMessagingPath("\\$backup"))
        assertNotEquals(normalizedMessagingPath(mediaStore), normalizedMessagingPath("Media/WhatsApp Business Images/IMG-1.jpg"))
    }
}
