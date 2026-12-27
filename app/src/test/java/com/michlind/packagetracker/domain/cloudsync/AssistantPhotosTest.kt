package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantPhotosTest {

    private fun pkg(photo: String?, assistantPhoto: String? = null, itemPhotos: List<String> = emptyList()) =
        TrackedPackage(
            id = 1, trackingNumber = "", name = "Wipers", photoUri = photo, status = PackageStatus.ORDER_PLACED,
            statusDescription = "", lastEvent = null, events = emptyList(), lastUpdated = 0L, isReceived = false,
            createdAt = 0L, estimatedDeliveryTime = null, daysInTransit = null, originCountry = null,
            destCountry = null, itemPhotoUris = itemPhotos, assistantPhotoUri = assistantPhoto
        )

    @Test
    fun `a package without a photo gets one`() {
        assertTrue(AssistantPhotos.mayReplace(pkg(photo = null)))
        assertTrue(AssistantPhotos.mayReplace(pkg(photo = "")))
    }

    @Test
    fun `a photo the assistant supplied earlier may be replaced`() {
        assertTrue(AssistantPhotos.mayReplace(pkg(photo = "file:///a/assistant_1.jpg", assistantPhoto = "file:///a/assistant_1.jpg")))
    }

    @Test
    fun `a photo the user chose is kept`() {
        // The user replaced the assistant's photo with one of their own.
        assertFalse(AssistantPhotos.mayReplace(pkg(photo = "file:///a/mine.jpg", assistantPhoto = "file:///a/assistant_1.jpg")))
    }

    @Test
    fun `a photo of unknown origin is kept`() {
        assertFalse(AssistantPhotos.mayReplace(pkg(photo = "file:///a/8200000001.jpg")))
        assertFalse(AssistantPhotos.mayReplace(pkg(photo = "content://media/42")))
    }

    @Test
    fun `the photos of an order with several items are kept`() {
        assertFalse(AssistantPhotos.mayReplace(pkg(photo = null, itemPhotos = listOf("file:///a/1.jpg", "file:///a/2.jpg"))))
    }

    @Test
    fun `the activity entry says why a photo was not added and nothing when it was`() {
        assertNull(AssistantPhotos.note(null))
        assertNull(AssistantPhotos.note(AssistantPhotos.RESULT_ADDED))
        assertEquals(
            "Photo not added: larger than 5 MB",
            AssistantPhotos.note(AssistantPhotos.notAdded("larger than 5 MB"))
        )
    }
}
