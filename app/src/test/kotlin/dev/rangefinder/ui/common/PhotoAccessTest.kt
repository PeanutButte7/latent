package dev.rangefinder.ui.common

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import dev.rangefinder.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoAccessTest {
    private fun access(sdk: Int, vararg granted: String) = photoAccess(sdk) { it in granted }

    @Test
    fun `selected photos are not all photos`() {
        assertEquals(PhotoAccess.All, access(36, READ_MEDIA_IMAGES, READ_MEDIA_VIDEO))
        assertEquals(PhotoAccess.Selected, access(36, READ_MEDIA_VISUAL_USER_SELECTED))
        assertEquals(PhotoAccess.None, access(36))
        assertEquals(PhotoAccess.None, access(33, READ_EXTERNAL_STORAGE))
        assertEquals(PhotoAccess.All, access(32, READ_EXTERNAL_STORAGE))
        assertEquals(PhotoAccess.None, access(31))
    }

    @Test
    fun `offers the settings once Android does not ask any more`() {
        assertNull(photoAccessNotice(PhotoAccess.All, asks = false))
        assertEquals(R.string.library_access_allow, photoAccessNotice(PhotoAccess.None, asks = true)?.action)
        assertEquals(R.string.library_access_settings, photoAccessNotice(PhotoAccess.None, asks = false)?.action)
        assertEquals(R.string.library_access_selected, photoAccessNotice(PhotoAccess.Selected, asks = true)?.text)
        assertEquals(R.string.library_access_settings, photoAccessNotice(PhotoAccess.Selected, asks = false)?.action)
    }
}
