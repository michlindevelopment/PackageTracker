package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.TrackedPackage

/** A change request read from the cloud, exactly as it was written there. */
data class CloudCommand(
    val id: String,
    val type: String?,
    val packageId: String?,
    val value: String?,
    val createdAtMs: Long = 0L,
    /** Every text field of the request, by its name in the cloud. */
    val text: Map<String, String> = emptyMap(),
    /** Every time field of the request (epoch ms), by its name in the cloud. */
    val times: Map<String, Long> = emptyMap(),
    /** Every number field of the request, by its name in the cloud. */
    val numbers: Map<String, Double> = emptyMap()
)

sealed interface CloudCommandDecision {
    /** Safe to apply: set [value] as the local tracking number of [packageId]. */
    data class Apply(
        val packageId: Long,
        val packageName: String,
        val value: String,
        val previousValue: String?
    ) : CloudCommandDecision {
        /** The package already holds this value; nothing visible changes. */
        val isNoOp: Boolean get() = previousValue == value
    }

    data class Reject(val reason: String) : CloudCommandDecision
}

/**
 * Decides what to do with a command an assistant left in the cloud. Pure
 * Kotlin so the rules are covered by unit tests.
 *
 * Deliberately narrow: one command type, an exact package id, a plain value.
 * Anything else is rejected with a reason and nothing is ever guessed.
 */
object CloudCommandValidator {

    const val TYPE_SET_LOCAL_TRACKING = "set_local_tracking"

    const val REASON_UNKNOWN_TYPE = "unknown_type"
    const val REASON_SENDER_NOT_ALLOWED = "sender_not_allowed"
    const val REASON_INVALID_PACKAGE_ID = "invalid_package_id"
    const val REASON_UNKNOWN_PACKAGE = "unknown_package"
    const val REASON_INVALID_VALUE = "invalid_value"

    private val VALUE = Regex("^[A-Za-z0-9-]{6,40}$")
    private val PACKAGE_ID = Regex("^[0-9]{1,18}$")

    fun isValidValue(value: String): Boolean = VALUE.matches(value)

    /**
     * @param allowed an assistant is connected and this ability is switched on.
     * @param findPackage looks a package up by its exact local id.
     */
    suspend fun validate(
        command: CloudCommand,
        allowed: Boolean,
        findPackage: suspend (Long) -> TrackedPackage?
    ): CloudCommandDecision {
        if (command.type != TYPE_SET_LOCAL_TRACKING) {
            return CloudCommandDecision.Reject(REASON_UNKNOWN_TYPE)
        }
        // The security rules already check this; checking again means a
        // loosened rule or a switch flipped a moment ago cannot change local data.
        if (!allowed) {
            return CloudCommandDecision.Reject(REASON_SENDER_NOT_ALLOWED)
        }
        val rawId = command.packageId?.trim().orEmpty()
        if (!PACKAGE_ID.matches(rawId)) {
            return CloudCommandDecision.Reject(REASON_INVALID_PACKAGE_ID)
        }
        val value = command.value?.trim().orEmpty()
        if (!isValidValue(value)) {
            return CloudCommandDecision.Reject(REASON_INVALID_VALUE)
        }
        val pkg = findPackage(rawId.toLong())
            ?: return CloudCommandDecision.Reject(REASON_UNKNOWN_PACKAGE)
        return CloudCommandDecision.Apply(
            packageId = pkg.id,
            packageName = pkg.name.ifBlank { pkg.trackingNumber }.ifBlank { "Package ${pkg.id}" },
            value = value,
            previousValue = pkg.localTrackingNumber?.trim()?.takeIf { it.isNotEmpty() }
        )
    }
}
