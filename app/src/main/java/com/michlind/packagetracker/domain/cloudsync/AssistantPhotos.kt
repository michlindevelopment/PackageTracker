package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.TrackedPackage

/** The rules for a picture the user's assistant supplies for a package. */
object AssistantPhotos {

    /** What the request and the activity entry say once the picture is in place. */
    const val RESULT_ADDED = "added"

    /** Stored before the attempt, so a picture is tried once even if the app is stopped meanwhile. */
    const val REASON_INTERRUPTED = "the download was interrupted"
    const val REASON_HAS_PHOTO = "the package already has a photo"
    const val REASON_PACKAGE_GONE = "the package is gone"
    const val REASON_UNDONE = "the request was undone"

    fun notAdded(reason: String): String = "not added: $reason"

    /**
     * May the assistant's picture become the photo of [pkg]? Only when it
     * has no photo, or its photo is one the assistant supplied earlier. A
     * photo the user chose and the shop's own photos are never replaced;
     * when it is not known where a photo came from, it is kept.
     */
    fun mayReplace(pkg: TrackedPackage): Boolean =
        pkg.itemPhotoUris.isEmpty() &&
            (pkg.photoUri.isNullOrBlank() || pkg.photoUri == pkg.assistantPhotoUri)

    /** The line for the activity entry; null when there is nothing to say. */
    fun note(result: String?): String? =
        result?.takeIf { it != RESULT_ADDED }?.let { "Photo $it" }
}
