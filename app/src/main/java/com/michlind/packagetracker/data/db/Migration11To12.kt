package com.michlind.packagetracker.data.db

/**
 * Database version 11 to 12: packages from the user's assistant.
 *
 * Plain SQL in a plain object, so a unit test can run it against a copy of
 * the released schema and compare the result with what Room expects
 * (app/schemas). A mismatch there would otherwise only show as a crash on a
 * phone that updates the app.
 */
object Migration11To12 {
    val STATEMENTS: List<String> = listOf(
        "ALTER TABLE packages ADD COLUMN assistantEventsJson TEXT",
        "ALTER TABLE packages ADD COLUMN orderNumber TEXT",
        "CREATE TABLE IF NOT EXISTS assistant_activity (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
            "commandId TEXT NOT NULL, " +
            "type TEXT NOT NULL, " +
            "state TEXT NOT NULL, " +
            "reason TEXT, " +
            "packageId INTEGER, " +
            "packageName TEXT NOT NULL, " +
            "summary TEXT NOT NULL, " +
            "payloadJson TEXT, " +
            "undoJson TEXT, " +
            "createdAt INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS index_assistant_activity_commandId " +
            "ON assistant_activity(commandId)",
        "CREATE TABLE IF NOT EXISTS assistant_source_keys (" +
            "sourceKey TEXT NOT NULL, " +
            "packageId INTEGER NOT NULL, " +
            "createdAt INTEGER NOT NULL, " +
            "PRIMARY KEY(sourceKey))"
    )
}
