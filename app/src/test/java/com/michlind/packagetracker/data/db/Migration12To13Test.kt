package com.michlind.packagetracker.data.db

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * The 12 -> 13 migration and the two statements that guard a package's
 * photo, run on a real SQLite database (in memory, on the JVM).
 */
class Migration12To13Test {

    private val schemaDir = File("schemas/com.michlind.packagetracker.data.db.PackageDatabase")

    private fun schema(version: Int): JsonObject =
        JsonParser.parseString(File(schemaDir, "$version.json").readText()).asJsonObject.getAsJsonObject("database")

    private fun open(): Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun create(db: Connection, version: Int) {
        db.createStatement().use { st ->
            for (entity in schema(version).getAsJsonArray("entities")) {
                val table = entity.asJsonObject
                val name = table.get("tableName").asString
                st.execute(table.get("createSql").asString.replace("\${TABLE_NAME}", name))
                for (index in table.getAsJsonArray("indices") ?: JsonArray()) {
                    st.execute(index.asJsonObject.get("createSql").asString.replace("\${TABLE_NAME}", name))
                }
            }
        }
    }

    private fun rows(db: Connection, sql: String): List<List<String?>> =
        db.createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                val columns = rs.metaData.columnCount
                buildList { while (rs.next()) add((1..columns).map { rs.getString(it) }) }
            }
        }

    private fun shape(db: Connection): Map<String, Any> {
        val tables = rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
            .map { it[0]!! }
        return tables.associateWith { table ->
            val columns = rows(db, "PRAGMA table_info(`$table`)").map { it.drop(1) }.sortedBy { it[0] }
            val indexes = rows(db, "PRAGMA index_list(`$table`)")
                .filter { it[3] == "c" }
                .map { index -> Triple(index[1], index[2], rows(db, "PRAGMA index_info(`${index[1]}`)").map { it[2] }) }
                .sortedBy { it.first }
            columns to indexes
        }
    }

    private fun migrated(): Connection = open().also { db ->
        create(db, 12)
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO packages (id, trackingNumber, name, photoUri, status, statusDescription, lastEventDescription, " +
                    "lastEventTime, lastUpdated, isReceived, createdAt, eventsJson, itemPhotosJson) VALUES " +
                    "(1, '', 'No photo', NULL, 'ORDER_PLACED', '', '', 0, 0, 0, 1, '[]', NULL), " +
                    "(2, 'LP2', 'Shop photo', 'file:///p/ali_images/8200000002.jpg', 'IN_TRANSIT', '', '', 0, 0, 0, 2, '[]', NULL), " +
                    "(3, 'LP3', 'Several items', NULL, 'IN_TRANSIT', '', '', 0, 0, 0, 3, '[]', '[\"file:///p/a.jpg\",\"file:///p/b.jpg\"]'), " +
                    "(4, '', 'Empty photo', '', 'ORDER_PLACED', '', '', 0, 0, 0, 4, '[]', '[]')"
            )
            st.execute(
                "INSERT INTO assistant_activity (commandId, type, state, packageId, packageName, summary, createdAt) " +
                    "VALUES ('cmd1', 'add_package', 'applied', 1, 'No photo', '', 1)"
            )
            Migration12To13.STATEMENTS.forEach(st::execute)
        }
    }

    @Test
    fun `migrated database has exactly the shape of a new one`() {
        val migrated = migrated()
        val fresh = open().also { create(it, 13) }
        assertEquals(shape(fresh), shape(migrated))
        migrated.close()
        fresh.close()
    }

    @Test
    fun `existing rows survive and get empty new columns`() {
        val db = migrated()
        assertEquals(
            listOf(
                listOf("1", "No photo", null, null, null),
                listOf("2", "Shop photo", "file:///p/ali_images/8200000002.jpg", null, null),
                listOf("3", "Several items", null, null, null),
                listOf("4", "Empty photo", "", null, null)
            ),
            rows(db, "SELECT id, name, photoUri, carrierStatus, assistantPhotoUri FROM packages ORDER BY id")
        )
        assertEquals(
            listOf(listOf("cmd1", "applied", null, null, null, null)),
            rows(db, "SELECT commandId, state, imageUrl, imageResult, imageFile, imagePrev FROM assistant_activity")
        )
        db.close()
    }

    // --- the photo guard -----------------------------------------------------

    // Room binds by name; here the names are bound in the order they first appear.
    private fun run(db: Connection, sql: String, vararg values: Pair<String, Any?>): Int {
        val names = Regex(":([a-z]+)").findAll(sql).map { it.groupValues[1] }.distinct().toList()
        val byName = values.toMap()
        return db.prepareStatement(sql).use { st ->
            names.forEachIndexed { index, name -> st.setObject(index + 1, byName.getValue(name)) }
            st.executeUpdate()
        }
    }

    private fun photo(db: Connection, id: Int) =
        rows(db, "SELECT photoUri, assistantPhotoUri FROM packages WHERE id = $id").single()

    private val first = "file:///p/ali_images/assistant_1.jpg"
    private val second = "file:///p/ali_images/assistant_2.jpg"

    @Test
    fun `a package without a photo gets the assistant's picture`() {
        val db = migrated()
        assertEquals(1, run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 1))
        assertEquals(listOf(first, first), photo(db, 1))
        assertEquals(1, run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 4))
        db.close()
    }

    @Test
    fun `the assistant's own picture may be replaced by a newer one`() {
        val db = migrated()
        run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 1)
        assertEquals(1, run(db, AssistantPhotoSql.SET, "uri" to second, "id" to 1))
        assertEquals(listOf(second, second), photo(db, 1))
        db.close()
    }

    @Test
    fun `the shop's photo and the photos of several items are never replaced`() {
        val db = migrated()
        assertEquals(0, run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 2))
        assertEquals(listOf("file:///p/ali_images/8200000002.jpg", null), photo(db, 2))
        assertEquals(0, run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 3))
        assertEquals(listOf(null, null), photo(db, 3))
        db.close()
    }

    @Test
    fun `a photo the user chose after the assistant's is never replaced`() {
        val db = migrated()
        run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 1)
        // The user picks a photo: only photoUri changes, as the app writes it.
        db.createStatement().use { it.execute("UPDATE packages SET photoUri = 'file:///p/ali_images/mine.jpg' WHERE id = 1") }
        assertEquals(0, run(db, AssistantPhotoSql.SET, "uri" to second, "id" to 1))
        assertEquals("file:///p/ali_images/mine.jpg", photo(db, 1)[0])
        db.close()
    }

    @Test
    fun `undo puts back the state before`() {
        val db = migrated()
        // No photo before.
        run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 1)
        assertEquals(1, run(db, AssistantPhotoSql.RESTORE, "previous" to null, "id" to 1, "current" to first))
        assertEquals(listOf(null, null), photo(db, 1))
        // An earlier picture of the assistant before.
        run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 1)
        run(db, AssistantPhotoSql.SET, "uri" to second, "id" to 1)
        assertEquals(1, run(db, AssistantPhotoSql.RESTORE, "previous" to first, "id" to 1, "current" to second))
        assertEquals(listOf(first, first), photo(db, 1))
        db.close()
    }

    @Test
    fun `undo leaves a photo alone that was changed since`() {
        val db = migrated()
        run(db, AssistantPhotoSql.SET, "uri" to first, "id" to 1)
        db.createStatement().use { it.execute("UPDATE packages SET photoUri = 'file:///p/ali_images/mine.jpg' WHERE id = 1") }
        assertEquals(0, run(db, AssistantPhotoSql.RESTORE, "previous" to null, "id" to 1, "current" to first))
        assertEquals("file:///p/ali_images/mine.jpg", photo(db, 1)[0])
        db.close()
    }

    @Test
    fun `received packages are not looked up`() {
        val db = migrated()
        db.createStatement().use { it.execute("UPDATE packages SET isReceived = 1 WHERE id = 2") }
        assertEquals(listOf("3"), rows(db, RefreshSql.ELIGIBLE).map { it[0] })
        // Moved out of Received again: updates resume.
        db.createStatement().use { it.execute("UPDATE packages SET isReceived = 0 WHERE id = 2") }
        assertEquals(listOf("2", "3"), rows(db, RefreshSql.ELIGIBLE).map { it[0] })
        db.close()
    }
}
