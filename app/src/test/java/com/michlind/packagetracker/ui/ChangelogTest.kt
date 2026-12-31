package com.michlind.packagetracker.ui

import com.michlind.packagetracker.ui.changelog.Changelog
import org.junit.Assert.assertEquals
import org.junit.Test

class ChangelogTest {
    @Test
    fun `new things come first, then improvements, then fixes`() {
        val kinds = Changelog.ITEMS.map { it.kind }
        assertEquals(kinds.sorted(), kinds)
    }
}
