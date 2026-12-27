package com.michlind.packagetracker.domain.cloudsync

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class DeadlineTest {

    @Test
    fun aBlockThatReturnsNullIsNotATimeout() = runBlocking {
        // Firebase write tasks complete with null (Task<Void>). This used to
        // be reported as "Cloud sync timed out" on every successful upload.
        val result: Any? = withDeadline(1_000) { null }
        assertNull(result)
    }

    @Test
    fun theValueIsReturned() = runBlocking {
        assertEquals(42, withDeadline(1_000) { 42 })
    }

    @Test
    fun runningOutOfTimeIsReportedAsATimeout() = runBlocking {
        try {
            withDeadline(20) { delay(5_000) }
            fail("expected a timeout")
        } catch (e: CloudTimeoutException) {
            assertTrue(e is IOException)
        }
    }

    @Test
    fun otherFailuresPassThroughUnchanged() = runBlocking {
        try {
            withDeadline<Unit>(1_000) { throw IllegalStateException("boom") }
            fail("expected the original exception")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
    }
}
