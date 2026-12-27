package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.cloudsync.AssistantFirstSync.Outcome
import com.michlind.packagetracker.domain.cloudsync.AssistantFirstSync.Step
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantFirstSyncTest {

    private val ready = AssistantReadBack(200, hasSnapshot = true)
    private val empty = AssistantReadBack(200, hasSnapshot = false)
    private val missing = AssistantReadBack(404, hasSnapshot = false)

    private class Fake(
        var link: Boolean = false,
        var reads: MutableList<AssistantReadBack> = mutableListOf(),
        var failCreate: Boolean = false,
        var failUpload: Boolean = false,
        var uploadDelayMs: Long = 0
    ) : AssistantFirstSync.Ops {
        val calls = mutableListOf<String>()
        var linksCreated = 0
        var checked = false

        override suspend fun hasLink() = link
        override suspend fun createLink() {
            calls += "create"
            if (failCreate) throw IllegalStateException("no network")
            linksCreated++
            link = true
        }
        override suspend fun uploadSummary() {
            calls += "upload"
            delay(uploadDelayMs)
            if (failUpload) throw IllegalStateException("upload refused")
        }
        override suspend fun readBack(): AssistantReadBack {
            calls += "read"
            return if (reads.size > 1) reads.removeAt(0) else reads.first()
        }
        override suspend fun markChecked() {
            calls += "checked"
            checked = true
        }
    }

    private fun run(fake: Fake, timeoutMs: Long = 2_000) =
        runBlocking { AssistantFirstSync(fake, timeoutMs = timeoutMs, retryDelayMs = 5).run() }

    @Test
    fun `link, upload, read back, and only then checked`() {
        val fake = Fake(reads = mutableListOf(ready))
        assertEquals(Outcome.Ready, run(fake))
        assertEquals(listOf("create", "upload", "read", "checked"), fake.calls)
        assertTrue(fake.checked)
    }

    @Test
    fun `an empty package list is fine as long as the summary is there`() {
        val body = """{"name":"x","fields":{"snapshot":{"mapValue":{"fields":{"packages":{"arrayValue":{}}}}}}}"""
        assertTrue(AssistantReadBack.of(200, body).isReady)
    }

    @Test
    fun `only HTTP 200 with a summary counts`() {
        assertFalse(AssistantReadBack.of(200, """{"fields":{"abilities":{"mapValue":{}}}}""").isReady)
        assertFalse(AssistantReadBack.of(200, """{"name":"x"}""").isReady)
        assertFalse(AssistantReadBack.of(200, "not json").isReady)
        assertFalse(AssistantReadBack.of(200, null).isReady)
        assertFalse(AssistantReadBack.of(404, """{"fields":{"snapshot":{"mapValue":{}}}}""").isReady)
        assertFalse(AssistantReadBack.of(403, "").isReady)
    }

    @Test
    fun `it waits for the summary to appear`() {
        val fake = Fake(reads = mutableListOf(empty, empty, ready))
        assertEquals(Outcome.Ready, run(fake))
        assertEquals(listOf("create", "upload", "read", "read", "read", "checked"), fake.calls)
    }

    @Test
    fun `a summary that never appears is a timeout and nothing is marked`() {
        val fake = Fake(reads = mutableListOf(missing))
        val outcome = run(fake, timeoutMs = 60) as Outcome.Failed
        assertEquals(Step.READ_BACK, outcome.step)
        assertTrue(outcome.timedOut)
        assertEquals("HTTP 404", outcome.detail)
        assertFalse(fake.checked)
    }

    @Test
    fun `a slow upload is a timeout too`() {
        val fake = Fake(reads = mutableListOf(ready), uploadDelayMs = 500)
        val outcome = run(fake, timeoutMs = 50) as Outcome.Failed
        assertEquals(Step.UPLOAD, outcome.step)
        assertTrue(outcome.timedOut)
        assertFalse(fake.checked)
    }

    @Test
    fun `a failed upload stops before the read and nothing is marked`() {
        val fake = Fake(reads = mutableListOf(ready), failUpload = true)
        val outcome = run(fake) as Outcome.Failed
        assertEquals(Step.UPLOAD, outcome.step)
        assertFalse(outcome.timedOut)
        assertEquals(listOf("create", "upload"), fake.calls)
        assertFalse(fake.checked)
    }

    @Test
    fun `trying again reuses the link instead of making another`() {
        val fake = Fake(reads = mutableListOf(ready), failUpload = true)
        assertTrue(run(fake) is Outcome.Failed)
        fake.failUpload = false
        assertEquals(Outcome.Ready, run(fake))
        assertEquals(1, fake.linksCreated)
        assertEquals(listOf("create", "upload", "upload", "read", "checked"), fake.calls)
    }

    @Test
    fun `a link that could not be created is tried again, still only one in the end`() {
        val fake = Fake(reads = mutableListOf(ready), failCreate = true)
        val first = run(fake) as Outcome.Failed
        assertEquals(Step.CREATE_LINK, first.step)
        fake.failCreate = false
        assertEquals(Outcome.Ready, run(fake))
        assertEquals(1, fake.linksCreated)
    }

    @Test
    fun `the report never carries the key or an address`() {
        val key = "A".repeat(43)
        val fake = object : AssistantFirstSync.Ops {
            override suspend fun hasLink() = true
            override suspend fun createLink() = Unit
            override suspend fun uploadSummary() {
                throw IllegalStateException("failed for https://firestore.googleapis.com/v1/x/assistant_links/$key")
            }
            override suspend fun readBack() = ready
            override suspend fun markChecked() = Unit
        }
        val outcome = runBlocking { AssistantFirstSync(fake).run() } as Outcome.Failed
        assertFalse(outcome.detail.contains(key))
    }
}
