package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode.AUTOMATIC
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode.ASK_FIRST
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode.CUSTOM
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode.OFF
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode.Stored
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantPackageModeTest {

    @Test
    fun `each choice stores exactly these values`() {
        assertEquals(Stored(canAdd = false, canUpdate = false, askBeforeAdding = false), OFF.stored())
        assertEquals(Stored(canAdd = true, canUpdate = true, askBeforeAdding = true), ASK_FIRST.stored())
        assertEquals(Stored(canAdd = true, canUpdate = true, askBeforeAdding = false), AUTOMATIC.stored())
        assertNull(CUSTOM.stored())
    }

    @Test
    fun `existing values map to a choice`() {
        // Add and update on: the ask setting is kept.
        assertEquals(AUTOMATIC, AssistantPackageMode.of(canAdd = true, canUpdate = true, askBeforeAdding = false))
        assertEquals(ASK_FIRST, AssistantPackageMode.of(canAdd = true, canUpdate = true, askBeforeAdding = true))
        // Both off is Off, whatever "ask" says.
        assertEquals(OFF, AssistantPackageMode.of(canAdd = false, canUpdate = false, askBeforeAdding = false))
        assertEquals(OFF, AssistantPackageMode.of(canAdd = false, canUpdate = false, askBeforeAdding = true))
    }

    @Test
    fun `only one of the two on is shown as it is, never rounded to a choice`() {
        for (ask in listOf(true, false)) {
            assertEquals(CUSTOM, AssistantPackageMode.of(canAdd = true, canUpdate = false, askBeforeAdding = ask))
            assertEquals(CUSTOM, AssistantPackageMode.of(canAdd = false, canUpdate = true, askBeforeAdding = ask))
        }
    }

    @Test
    fun `a choice reads back as itself`() {
        for (mode in listOf(OFF, ASK_FIRST, AUTOMATIC)) {
            val s = mode.stored()!!
            assertEquals(mode, AssistantPackageMode.of(s.canAdd, s.canUpdate, s.askBeforeAdding))
        }
    }

    @Test
    fun `the local courier switch plays no part`() {
        val on = setOf(AssistantAbility.SET_LOCAL_TRACKING, AssistantAbility.ADD_PACKAGE, AssistantAbility.UPDATE_TRACKING)
        assertEquals(AUTOMATIC, AssistantPackageMode.of(on, askBeforeAdding = false))
        assertEquals(OFF, AssistantPackageMode.of(setOf(AssistantAbility.SET_LOCAL_TRACKING), askBeforeAdding = false))
        assertEquals(CUSTOM, AssistantPackageMode.of(setOf(AssistantAbility.UPDATE_TRACKING), askBeforeAdding = false))
    }
}
