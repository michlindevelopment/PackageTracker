package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep.CONNECT
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep.DONE
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep.PERMISSIONS
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep.PREPARING
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep.WELCOME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantSetupStepTest {

    private val nothingDone = AssistantSetupProgress(signedIn = false, assistantConnected = false, verified = false)
    private val signedIn = nothingDone.copy(signedIn = true)
    private val linked = signedIn.copy(assistantConnected = true)
    private val checked = linked.copy(verified = true)

    @Test
    fun `four pages, with the wait belonging to the second`() {
        assertEquals(4, AssistantSetupStep.pageCount)
        assertEquals(listOf(0, 1, 1, 2, 3), AssistantSetupStep.entries.map { it.page })
    }

    @Test
    fun `back never leads into the wait`() {
        assertNull(WELCOME.previous())
        assertEquals(WELCOME, PERMISSIONS.previous())
        assertEquals(PERMISSIONS, PREPARING.previous())
        assertEquals(PERMISSIONS, CONNECT.previous())
        assertEquals(CONNECT, DONE.previous())
        assertEquals(PREPARING, PERMISSIONS.next())
        assertNull(DONE.next())
    }

    @Test
    fun `an unknown saved step starts from the top`() {
        assertEquals(WELCOME, AssistantSetupStep.fromSaved(-1))
        assertEquals(WELCOME, AssistantSetupStep.fromSaved(99))
        assertEquals(CONNECT, AssistantSetupStep.fromSaved(CONNECT.ordinal))
    }

    @Test
    fun `steps saved by the six-screen setup are carried over`() {
        assertEquals(-1, AssistantSetupStep.fromLegacyOrdinal(-1))
        assertEquals(WELCOME.ordinal, AssistantSetupStep.fromLegacyOrdinal(0))
        assertEquals(WELCOME.ordinal, AssistantSetupStep.fromLegacyOrdinal(1))
        assertEquals(PERMISSIONS.ordinal, AssistantSetupStep.fromLegacyOrdinal(2))
        assertEquals(PERMISSIONS.ordinal, AssistantSetupStep.fromLegacyOrdinal(3))
        assertEquals(CONNECT.ordinal, AssistantSetupStep.fromLegacyOrdinal(4))
        assertEquals(DONE.ordinal, AssistantSetupStep.fromLegacyOrdinal(5))
    }

    @Test
    fun `the first page needs the sign-in`() {
        assertFalse(nothingDone.canLeave(WELCOME))
        assertTrue(signedIn.canLeave(WELCOME))
        assertTrue(signedIn.canLeave(PERMISSIONS))
    }

    @Test
    fun `the wait is left only when the first upload was checked`() {
        assertFalse(signedIn.canLeave(PREPARING))
        assertFalse(linked.canLeave(PREPARING))
        assertTrue(checked.canLeave(PREPARING))
    }

    @Test
    fun `it resumes where it was left`() {
        listOf(WELCOME, PERMISSIONS, CONNECT, DONE).forEach { assertEquals(it, checked.resumeAt(it)) }
        assertEquals(WELCOME, nothingDone.resumeAt(WELCOME))
        assertEquals(PERMISSIONS, signedIn.resumeAt(PERMISSIONS))
    }

    @Test
    fun `someone signed in is not shown the sign-in page`() {
        assertEquals(WELCOME, nothingDone.openAt(WELCOME))
        assertEquals(PERMISSIONS, signedIn.openAt(WELCOME))
        assertEquals(PERMISSIONS, signedIn.openAt(CONNECT))
        assertEquals(CONNECT, checked.openAt(CONNECT))
        // And Back does not lead there either.
        assertNull(PERMISSIONS.previous(signInSkipped = true))
        assertEquals(PERMISSIONS, CONNECT.previous(signInSkipped = true))
    }

    @Test
    fun `closed during the wait, it comes back to the wait and checks again`() {
        assertEquals(PREPARING, linked.resumeAt(PREPARING))
        // Once the check has passed the wait is over.
        assertEquals(CONNECT, checked.resumeAt(PREPARING))
    }

    @Test
    fun `nobody reaches the prompt and the key before the check passed`() {
        assertEquals(PREPARING, linked.resumeAt(CONNECT))
        assertEquals(PREPARING, linked.resumeAt(DONE))
        // Going back to change what it may do is still possible.
        assertEquals(PERMISSIONS, linked.resumeAt(PERMISSIONS))
    }

    @Test
    fun `it never resumes past what was actually done`() {
        // Signed out since the setup was left.
        for (step in AssistantSetupStep.entries) assertEquals(WELCOME, nothingDone.resumeAt(step))
        // No link (never created, or disconnected since): back to the page with "Create key",
        // and never into the wait, which would create one unasked.
        assertEquals(PERMISSIONS, signedIn.resumeAt(PREPARING))
        assertEquals(PERMISSIONS, signedIn.resumeAt(CONNECT))
        assertEquals(PERMISSIONS, signedIn.resumeAt(DONE))
        assertEquals(WELCOME, signedIn.resumeAt(WELCOME))
    }

    @Test
    fun `the prompt and the key are locked until the check passed`() {
        assertFalse(AssistantCopyPolicy.canCopy(assistantConnected = false, verified = false))
        assertFalse(AssistantCopyPolicy.canCopy(assistantConnected = true, verified = false))
        assertFalse(AssistantCopyPolicy.canCopy(assistantConnected = false, verified = true))
        assertTrue(AssistantCopyPolicy.canCopy(assistantConnected = true, verified = true))
    }
}
