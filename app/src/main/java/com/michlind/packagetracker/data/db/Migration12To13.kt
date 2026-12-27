package com.michlind.packagetracker.data.db

/**
 * Database version 12 to 13: pictures the user's assistant supplies, and the
 * carrier's own status next to the status that is shown.
 *
 * Plain SQL in a plain object, like [Migration11To12], so a unit test can
 * compare the result with what Room expects.
 */
object Migration12To13 {
    val STATEMENTS: List<String> = listOf(
        "ALTER TABLE packages ADD COLUMN carrierStatus TEXT",
        "ALTER TABLE packages ADD COLUMN assistantPhotoUri TEXT",
        "ALTER TABLE assistant_activity ADD COLUMN imageUrl TEXT",
        "ALTER TABLE assistant_activity ADD COLUMN imageResult TEXT",
        "ALTER TABLE assistant_activity ADD COLUMN imageFile TEXT",
        "ALTER TABLE assistant_activity ADD COLUMN imagePrev TEXT"
    )
}
