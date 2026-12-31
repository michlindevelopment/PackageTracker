package com.michlind.packagetracker.data.preferences

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ManualAddPreferenceRepositoryTest {

    private fun repo() = ManualAddPreferenceRepository(RuntimeEnvironment.getApplication())

    @Test
    fun `adding by hand is shown until it is switched off, and stays off`() {
        assertTrue(repo().shown.value)
        val repo = repo()
        repo.setShown(false)
        assertFalse(repo.shown.value)
        assertFalse(repo().shown.value)
    }
}
