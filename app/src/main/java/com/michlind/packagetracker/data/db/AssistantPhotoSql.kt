package com.michlind.packagetracker.data.db

/**
 * The two statements that guard a package's photo against the assistant.
 * They are constants so a unit test can run exactly what the DAO runs.
 */
object AssistantPhotoSql {
    /**
     * Sets the picture an assistant request supplied, but only where there is
     * no photo at all or the current one also came from the assistant. A
     * photo the user chose or the shop's own is never replaced.
     */
    const val SET =
        "UPDATE packages SET photoUri = :uri, assistantPhotoUri = :uri WHERE id = :id " +
            "AND (photoUri IS NULL OR photoUri = '' OR photoUri = assistantPhotoUri) " +
            "AND (itemPhotosJson IS NULL OR itemPhotosJson = '' OR itemPhotosJson = '[]')"

    /** Undo of [SET]: back to the photo before, only while the photo is still the one that request put there. */
    const val RESTORE =
        "UPDATE packages SET photoUri = :previous, assistantPhotoUri = :previous WHERE id = :id AND photoUri = :current"
}
