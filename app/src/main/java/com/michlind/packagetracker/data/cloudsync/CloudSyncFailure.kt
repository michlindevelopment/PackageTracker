package com.michlind.packagetracker.data.cloudsync

import android.os.Build
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.domain.cloudsync.AssistantKey
import com.michlind.packagetracker.domain.cloudsync.CloudTimeoutException
import java.time.Instant

/**
 * A failed Cloud sync step, worded so it can be diagnosed from a screenshot
 * or a pasted text, without a cable.
 *
 * @param summary one line for the screen: which step failed and the error code.
 * @param details the same plus what surrounds it, for "Copy details". Holds no
 *   API key, password, token or package data.
 */
data class CloudSyncFailure(val summary: String, val details: String) {

    companion object {
        const val STEP_COMMANDS = "Reading assistant requests"
        const val STEP_UPLOAD = "Uploading packages"
        const val STEP_BACKUP = "Backing up packages"

        /** Short machine-style code of what went wrong, e.g. PERMISSION_DENIED. */
        fun codeOf(e: Throwable): String = when (e) {
            is CloudTimeoutException -> "DEADLINE_EXCEEDED"
            is FirebaseFirestoreException -> e.code.name
            is FirebaseAuthException -> e.errorCode
            is FirebaseNetworkException -> "NETWORK_ERROR"
            is FirebaseTooManyRequestsException -> "TOO_MANY_REQUESTS"
            else -> e.javaClass.simpleName.ifBlank { "ERROR" }
        }

        fun of(step: String, e: Throwable, extra: Map<String, Any?> = emptyMap()): CloudSyncFailure {
            val code = codeOf(e)
            val lines = buildList {
                add("Cloud sync failure")
                add("Time: ${Instant.now()}")
                add("Step: $step")
                add("Code: $code")
                add("Error: ${e.javaClass.name}: ${scrub(e.message)}")
                e.cause?.let { add("Cause: ${it.javaClass.name}: ${scrub(it.message)}") }
                extra.forEach { (key, value) -> add("$key: $value") }
                add("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})")
                add("Package: ${BuildConfig.APPLICATION_ID}")
                add("Project: ${BuildConfig.FIREBASE_PROJECT_ID}")
                add("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            }
            return CloudSyncFailure(summary = "$step: $code", details = lines.joinToString("\n"))
        }

        // Error texts come from libraries; make sure neither the API key nor
        // the assistant's key (part of a document path) can ride along.
        private fun scrub(text: String?): String {
            val key = BuildConfig.FIREBASE_API_KEY
            val clean = text.orEmpty()
            return AssistantKey.scrub(if (key.isBlank()) clean else clean.replace(key, "<api key>"))
        }
    }
}
