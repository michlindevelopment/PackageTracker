package com.michlind.packagetracker.domain.cloudsync

import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** What came back when the link was read with the key alone, the way an assistant reads it. */
data class AssistantReadBack(val httpCode: Int, val hasSnapshot: Boolean) {
    val isReady: Boolean get() = httpCode == 200 && hasSnapshot

    /** For an error report. Holds no address and no key. */
    fun describe(): String = when {
        isReady -> "HTTP 200, summary present"
        httpCode == 200 -> "HTTP 200, but no summary in it yet"
        else -> "HTTP $httpCode"
    }

    companion object {
        /** [body] is the answer of the database; only whether it holds a `snapshot` is taken from it. */
        fun of(httpCode: Int, body: String?): AssistantReadBack {
            val hasSnapshot = httpCode == 200 && runCatching {
                JsonParser.parseString(body.orEmpty()).asJsonObject
                    .getAsJsonObject("fields")
                    ?.getAsJsonObject(AssistantLinkFields.SNAPSHOT)
                    ?.has("mapValue") == true
            }.getOrDefault(false)
            return AssistantReadBack(httpCode, hasSnapshot)
        }
    }
}

/**
 * "Getting your packages ready": what happens between "Create key" and the
 * screen with the prompt and the key. In this order: create the link (only if
 * there is none, so trying again never makes a second one), upload the first
 * summary, then read it back with nothing but the key. Only when that read
 * returns the summary is the connection marked as checked, and only then may
 * the prompt and the key be copied.
 */
class AssistantFirstSync(
    private val ops: Ops,
    private val timeoutMs: Long = TIMEOUT_MS,
    private val retryDelayMs: Long = RETRY_DELAY_MS
) {
    interface Ops {
        suspend fun hasLink(): Boolean
        suspend fun createLink()
        suspend fun uploadSummary()
        suspend fun readBack(): AssistantReadBack
        suspend fun markChecked()
    }

    enum class Step { CREATE_LINK, UPLOAD, READ_BACK }

    sealed interface Outcome {
        data object Ready : Outcome
        /** [step] is where it stopped; [detail] is safe to show and to copy. */
        data class Failed(val step: Step, val timedOut: Boolean, val detail: String) : Outcome
    }

    suspend fun run(): Outcome {
        var step = Step.CREATE_LINK
        var lastRead: AssistantReadBack? = null
        return try {
            withTimeout(timeoutMs) {
                if (!ops.hasLink()) ops.createLink()
                step = Step.UPLOAD
                ops.uploadSummary()
                step = Step.READ_BACK
                while (true) {
                    val read = ops.readBack()
                    lastRead = read
                    if (read.isReady) break
                    delay(retryDelayMs)
                }
                ops.markChecked()
                Outcome.Ready
            }
        } catch (e: TimeoutCancellationException) {
            Outcome.Failed(step, timedOut = true, detail = lastRead?.describe() ?: "no answer in time")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome.Failed(
                step, timedOut = false,
                detail = AssistantKey.scrub(e.message ?: e.javaClass.simpleName)
            )
        }
    }

    companion object {
        const val TIMEOUT_MS = 20_000L
        const val RETRY_DELAY_MS = 1_500L
    }
}
