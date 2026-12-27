package com.michlind.packagetracker.data.db

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * The 11 -> 12 migration, run on a real SQLite database (in memory, on the
 * JVM): a database built from the released schema 11 and migrated must have
 * exactly the tables, columns and indexes of a fresh schema 12, which is what
 * Room checks on the phone, and must keep its rows.
 */
class Migration11To12Test {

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
                buildList {
                    while (rs.next()) add((1..columns).map { rs.getString(it) })
                }
            }
        }

    // Everything Room compares: per table its columns (name, type, not null,
    // default, primary key position) and its indexes with their columns.
    private fun shape(db: Connection): Map<String, Any> {
        val tables = rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
            .map { it[0]!! }
        return tables.associateWith { table ->
            val columns = rows(db, "PRAGMA table_info(`$table`)").map { it.drop(1) }.sortedBy { it[0] }
            val indexes = rows(db, "PRAGMA index_list(`$table`)")
                .filter { it[3] == "c" }
                .map { index ->
                    Triple(index[1], index[2], rows(db, "PRAGMA index_info(`${index[1]}`)").map { it[2] })
                }
                .sortedBy { it.first }
            columns to indexes
        }
    }

    @Test
    fun `migrated database has exactly the shape of a new one`() {
        val migrated = open().also { create(it, 11) }
        migrated.createStatement().use { st -> Migration11To12.STATEMENTS.forEach(st::execute) }
        val fresh = open().also { create(it, 12) }

        assertEquals(shape(fresh), shape(migrated))
        migrated.close()
        fresh.close()
    }

    @Test
    fun `existing packages survive and get empty new columns`() {
        val db = open().also { create(it, 11) }
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO packages (trackingNumber, name, status, statusDescription, lastEventDescription, " +
                    "lastEventTime, lastUpdated, isReceived, createdAt, eventsJson, externalOrderId, localTrackingNumber) " +
                    "VALUES ('LP001', 'Phone case', 'IN_TRANSIT', 'On the way', 'Left the warehouse', " +
                    "1000, 2000, 0, 500, '[]', 'ali:8200000001', 'IL-12345678')"
            )
            st.execute(
                "INSERT INTO packages (trackingNumber, name, status, statusDescription, lastEventDescription, " +
                    "lastEventTime, lastUpdated, isReceived, createdAt, eventsJson) " +
                    "VALUES ('', 'Typed in by hand', 'UNKNOWN', '', '', 0, 0, 1, 600, '[]')"
            )
            Migration11To12.STATEMENTS.forEach(st::execute)
        }

        val packages = rows(
            db,
            "SELECT trackingNumber, name, status, isReceived, externalOrderId, localTrackingNumber, " +
                "assistantEventsJson, orderNumber FROM packages ORDER BY id"
        )
        assertEquals(
            listOf(
                listOf("LP001", "Phone case", "IN_TRANSIT", "0", "ali:8200000001", "IL-12345678", null, null),
                listOf("", "Typed in by hand", "UNKNOWN", "1", null, null, null, null)
            ),
            packages
        )
        assertEquals("0", rows(db, "SELECT COUNT(*) FROM assistant_activity").single().single())
        assertEquals("0", rows(db, "SELECT COUNT(*) FROM assistant_source_keys").single().single())
        db.close()
    }

    @Test
    fun `one request can be logged only once`() {
        val db = open().also { create(it, 11) }
        db.createStatement().use { st ->
            Migration11To12.STATEMENTS.forEach(st::execute)
            val insert = "INSERT OR IGNORE INTO assistant_activity (commandId, type, state, packageName, summary, createdAt) " +
                "VALUES ('cmd1', 'add_package', 'applied', 'Headphones', '', 1)"
            st.execute(insert)
            st.execute(insert)
        }
        assertEquals("1", rows(db, "SELECT COUNT(*) FROM assistant_activity").single().single())
        db.close()
    }

    @Test
    fun `schema 11 is the released one`() {
        // Exported from the entity as released, before the assistant columns existed.
        val createSql = schema(11).getAsJsonArray("entities")
            .first { it.asJsonObject.get("tableName").asString == "packages" }
            .asJsonObject.get("createSql").asString
        assertTrue(!createSql.contains("assistantEventsJson") && !createSql.contains("orderNumber"))
    }
}
