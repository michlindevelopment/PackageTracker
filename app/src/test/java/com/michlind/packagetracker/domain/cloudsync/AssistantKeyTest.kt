package com.michlind.packagetracker.domain.cloudsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantKeyTest {

    // What firestore.rules accepts as the id of a link document.
    private val rulesFormat = Regex("^[A-Za-z0-9_-]{43}$")

    @Test
    fun `a key is 43 URL-safe characters, as the rules demand`() {
        repeat(200) {
            val key = AssistantKey.generate()
            assertEquals(43, key.length)
            assertTrue(key, rulesFormat.matches(key))
            assertTrue(AssistantKey.isValid(key))
            assertFalse(key.startsWith("__"))
        }
    }

    @Test
    fun `keys do not repeat`() {
        val keys = (1..500).map { AssistantKey.generate() }.toSet()
        assertEquals(500, keys.size)
    }

    @Test
    fun `a key carries all 32 random bytes`() {
        val ones = AssistantKey.generate { it.fill(1) }
        val twos = AssistantKey.generate { it.fill(2) }
        assertNotEquals(ones, twos)
        assertEquals(32, java.util.Base64.getUrlDecoder().decode(ones).size)
        assertTrue(java.util.Base64.getUrlDecoder().decode(ones).all { it == 1.toByte() })
    }

    @Test
    fun `a key that would start with two underscores is thrown away`() {
        // 0xFF bytes encode to "____...": ids of that form are reserved by the database.
        var calls = 0
        val key = AssistantKey.generate { bytes ->
            calls++
            bytes.fill(if (calls == 1) 0xFF.toByte() else 7)
        }
        assertEquals(2, calls)
        assertFalse(key.startsWith("__"))
    }

    @Test
    fun `anything else is not a key`() {
        val good = AssistantKey.generate { it.fill(5) }
        for (bad in listOf(null, "", good.dropLast(1), good + "A", good.replaceRange(3, 4, "/"),
            good.replaceRange(3, 4, "+"), good.replaceRange(3, 4, "="), "__" + good.drop(2))) {
            assertFalse(bad.toString(), AssistantKey.isValid(bad))
        }
    }

    @Test
    fun `an error text loses the key`() {
        val key = AssistantKey.generate { it.fill(9) }
        val text = "No document to update: projects/p/databases/(default)/documents/assistant_links/$key/commands/abc"
        val clean = AssistantKey.scrub(text)
        assertFalse(clean.contains(key))
        assertTrue(clean.contains("assistant_links/<key>/commands/abc"))
        assertEquals("nothing to hide", AssistantKey.scrub("nothing to hide"))
    }

    @Test
    fun `the masked form shows eight characters at most`() {
        val key = AssistantKey.generate { it.fill(9) }
        val masked = AssistantKey.masked(key)
        assertFalse(masked.contains(key))
        assertEquals(9, masked.length)
    }

    @Test
    fun `the stored abilities always hold all four switches`() {
        val none = AssistantLinkFields.abilities(emptySet(), askBeforeAdding = false)
        assertEquals(4, none.size)
        assertTrue(none.values.none { it })
        val some = AssistantLinkFields.abilities(setOf(AssistantAbility.ADD_PACKAGE), askBeforeAdding = true)
        assertEquals(
            mapOf(
                "can_set_local_tracking" to false, "can_add_package" to true,
                "can_update_tracking" to false, "ask_before_adding" to true
            ),
            some
        )
        assertEquals(setOf(AssistantAbility.ADD_PACKAGE), AssistantLinkFields.abilitiesOn(some))
    }

    @Test
    fun `only a real true switches an ability on`() {
        assertEquals(emptySet<AssistantAbility>(), AssistantLinkFields.abilitiesOn(null))
        assertEquals(
            emptySet<AssistantAbility>(),
            AssistantLinkFields.abilitiesOn(mapOf("can_add_package" to "true", "can_update_tracking" to 1))
        )
    }
}
