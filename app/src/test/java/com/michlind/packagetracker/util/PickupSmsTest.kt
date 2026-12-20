package com.michlind.packagetracker.util

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.util.PickupSms.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PickupSmsTest {

    // Real wording from a local courier, with the customer's name removed.
    private val waiting =
        "שלום לקוח איזה כיף :), משלוח AB123 ,שטר מטען  מסין ממתין לך בחנות  " +
            "המכולת,הרחוב 1 העיר.** יש לבקש מנקודת המסירה לחפש לפי מספר המשלוח או " +
            "לפי מספר שטר המטען.**  יש לאסוף את המשלוח תוך 3 ימי עסקים."

    private val onItsWay =
        "שלום לקוח משלוח AB123 בדרכו לישראל, לאחר שחרורו מהמכס המשלוח ישלח לנקודת " +
            "האיסוף המשויכת לכתובת שסופקה במועד ההזמנה. במידה והנקודה שבחרת לא תהיה " +
            "זמינה בעת הגעת המשלוח, הוא ישויך באופן אוטומטי ליחידה סמוכה ותשלח הודעת " +
            "איסוף בהתאם. יש להמתין להודעות נוספות ולא להגיע לנקודת המסירה."

    @Test
    fun `waiting-for-you message is a pickup notice`() {
        assertTrue(PickupSms.isPickupNotice(waiting))
    }

    @Test
    fun `on-its-way message is not a pickup notice`() {
        assertFalse(PickupSms.isPickupNotice(onItsWay))
    }

    @Test
    fun `english wording is recognised with any spacing of pick up`() {
        assertTrue(PickupSms.isPickupNotice("Your parcel is ready for pick-up at locker 12"))
        assertTrue(PickupSms.isPickupNotice("Your parcel is Ready for Pick up"))
        assertFalse(PickupSms.isPickupNotice("Your parcel will be sent to the pickup point"))
    }

    @Test
    fun `pickup notice moves an in-transit package to awaiting pickup`() {
        val status = PickupSms.resolve(
            PackageStatus.IN_TRANSIT, 1_000L,
            listOf(Message(onItsWay, 500L), Message(waiting, 2_000L))
        )
        assertEquals(PackageStatus.AWAITING_PICKUP, status)
    }

    @Test
    fun `transit messages alone change nothing`() {
        val status = PickupSms.resolve(
            PackageStatus.IN_TRANSIT, 1_000L, listOf(Message(onItsWay, 2_000L))
        )
        assertEquals(PackageStatus.IN_TRANSIT, status)
    }

    @Test
    fun `no messages change nothing`() {
        assertEquals(
            PackageStatus.CUSTOMS_IMPORT,
            PickupSms.resolve(PackageStatus.CUSTOMS_IMPORT, 1_000L, emptyList())
        )
    }

    @Test
    fun `a later ordinary cainiao event does not cancel the notice`() {
        val status = PickupSms.resolve(
            PackageStatus.IN_TRANSIT, 9_000L, listOf(Message(waiting, 2_000L))
        )
        assertEquals(PackageStatus.AWAITING_PICKUP, status)
    }

    @Test
    fun `delivered stays delivered`() {
        val status = PickupSms.resolve(
            PackageStatus.DELIVERED, 9_000L, listOf(Message(waiting, 2_000L))
        )
        assertEquals(PackageStatus.DELIVERED, status)
    }

    @Test
    fun `a later collected message ends the wait`() {
        val status = PickupSms.resolve(
            PackageStatus.IN_TRANSIT, 1_000L,
            listOf(Message(waiting, 2_000L), Message("המשלוח AB123 נמסר בהצלחה", 3_000L))
        )
        assertEquals(PackageStatus.IN_TRANSIT, status)
    }

    @Test
    fun `an exception reported after the notice is kept`() {
        val notice = listOf(Message(waiting, 2_000L))
        assertEquals(
            PackageStatus.EXCEPTION,
            PickupSms.resolve(PackageStatus.EXCEPTION, 3_000L, notice)
        )
        assertEquals(
            PackageStatus.AWAITING_PICKUP,
            PickupSms.resolve(PackageStatus.EXCEPTION, 1_000L, notice)
        )
    }
}
