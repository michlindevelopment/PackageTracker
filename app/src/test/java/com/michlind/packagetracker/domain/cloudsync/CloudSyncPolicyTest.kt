package com.michlind.packagetracker.domain.cloudsync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncPolicyTest {

    @Test
    fun uploadsOnlyWhenSignedInWithAConnectedAssistant() {
        assertTrue(CloudSyncPolicy.shouldUpload(signedIn = true, hasKey = true))
        assertFalse(CloudSyncPolicy.shouldUpload(signedIn = true, hasKey = false))
        assertFalse(CloudSyncPolicy.shouldUpload(signedIn = false, hasKey = true))
        assertFalse(CloudSyncPolicy.shouldUpload(signedIn = false, hasKey = false))
    }

    @Test
    fun backsUpWithoutAnAssistantButNeverOverABackupItHasNotRead() {
        fun backUp(signedIn: Boolean = true, enabled: Boolean = true, restored: Boolean = true, count: Int = 3) =
            CloudSyncPolicy.shouldBackUp(signedIn, enabled, restored, count)
        assertTrue(backUp())
        assertFalse(backUp(signedIn = false))
        assertFalse(backUp(enabled = false))
        assertFalse(backUp(restored = false))
        assertFalse(backUp(count = 0))
    }

    @Test
    fun readsTheCloudWheneverSignedIn() {
        assertTrue(CloudSyncPolicy.shouldReadCloud(signedIn = true))
        assertFalse(CloudSyncPolicy.shouldReadCloud(signedIn = false))
    }

    @Test
    fun leftoverDataIsTheOldSwitchOnWithNoAssistant() {
        assertTrue(CloudSyncPolicy.hasLeftoverData(legacySyncEnabled = true, signedIn = true, hasKey = false))
    }

    @Test
    fun noLeftoverNoticeWhenTheSwitchWasOff() {
        assertFalse(CloudSyncPolicy.hasLeftoverData(legacySyncEnabled = false, signedIn = true, hasKey = false))
    }

    @Test
    fun noLeftoverNoticeWhileAnAssistantIsConnected() {
        assertFalse(CloudSyncPolicy.hasLeftoverData(legacySyncEnabled = true, signedIn = true, hasKey = true))
    }

    @Test
    fun noLeftoverNoticeWhenSignedOut() {
        // Signed out nothing can be deleted; the notice comes back after signing in.
        assertFalse(CloudSyncPolicy.hasLeftoverData(legacySyncEnabled = true, signedIn = false, hasKey = false))
        assertFalse(CloudSyncPolicy.hasLeftoverData(legacySyncEnabled = true, signedIn = false, hasKey = true))
    }

    @Test
    fun theOldSwitchIsForgottenOnceAnAssistantIsConnected() {
        assertTrue(CloudSyncPolicy.shouldForgetLegacySwitch(legacySyncEnabled = true, hasKey = true))
        assertFalse(CloudSyncPolicy.shouldForgetLegacySwitch(legacySyncEnabled = true, hasKey = false))
        assertFalse(CloudSyncPolicy.shouldForgetLegacySwitch(legacySyncEnabled = false, hasKey = true))
    }

    @Test
    fun switchedOffBeforeButConnectedNowUploads() {
        // The old switch plays no part in the decision to upload.
        assertTrue(CloudSyncPolicy.shouldUpload(signedIn = true, hasKey = true))
        assertFalse(CloudSyncPolicy.hasLeftoverData(legacySyncEnabled = false, signedIn = true, hasKey = true))
    }
}
