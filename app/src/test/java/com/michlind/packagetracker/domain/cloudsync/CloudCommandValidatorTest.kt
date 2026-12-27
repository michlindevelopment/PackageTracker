package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudCommandValidatorTest {


    private fun pkg(
        id: Long,
        name: String = "Phone case",
        localTrackingNumber: String? = null,
        isReceived: Boolean = false
    ) = TrackedPackage(
        id = id,
        trackingNumber = "LP$id",
        name = name,
        photoUri = null,
        status = PackageStatus.IN_TRANSIT,
        statusDescription = "",
        lastEvent = null,
        events = emptyList(),
        lastUpdated = 0L,
        isReceived = isReceived,
        createdAt = 0L,
        estimatedDeliveryTime = null,
        daysInTransit = null,
        originCountry = null,
        destCountry = null,
        localTrackingNumber = localTrackingNumber
    )

    private val packages = listOf(
        pkg(7),
        pkg(8, localTrackingNumber = "OLD-123456"),
        pkg(9, isReceived = true),
        pkg(10, name = "")
    ).associateBy { it.id }

    private fun command(
        type: String? = "set_local_tracking",
        packageId: String? = "7",
        value: String? = "IL-12345678"
    ) = CloudCommand(id = "c1", type = type, packageId = packageId, value = value)

    private fun validate(command: CloudCommand, allowed: Boolean = true) = runBlocking {
        CloudCommandValidator.validate(command, allowed) { packages[it] }
    }

    private fun assertRejected(reason: String, decision: CloudCommandDecision) {
        assertEquals(CloudCommandDecision.Reject(reason), decision)
    }

    @Test
    fun validCommandIsApplied() {
        val decision = validate(command()) as CloudCommandDecision.Apply
        assertEquals(7L, decision.packageId)
        assertEquals("Phone case", decision.packageName)
        assertEquals("IL-12345678", decision.value)
        assertEquals(null, decision.previousValue)
        assertFalse(decision.isNoOp)
    }

    @Test
    fun previousValueIsReported() {
        val decision = validate(command(packageId = "8")) as CloudCommandDecision.Apply
        assertEquals("OLD-123456", decision.previousValue)
    }

    @Test
    fun sameValueIsANoOp() {
        val decision = validate(command(packageId = "8", value = "OLD-123456")) as CloudCommandDecision.Apply
        assertTrue(decision.isNoOp)
    }

    @Test
    fun valueIsTrimmed() {
        val decision = validate(command(value = "  IL-12345678 ")) as CloudCommandDecision.Apply
        assertEquals("IL-12345678", decision.value)
    }

    @Test
    fun receivedPackagesAreAccepted() {
        assertTrue(validate(command(packageId = "9")) is CloudCommandDecision.Apply)
    }

    @Test
    fun unnamedPackageFallsBackToItsTrackingNumber() {
        val decision = validate(command(packageId = "10")) as CloudCommandDecision.Apply
        assertEquals("LP10", decision.packageName)
    }

    @Test
    fun unknownTypesAreRejected() {
        assertRejected(CloudCommandValidator.REASON_UNKNOWN_TYPE, validate(command(type = "delete_package")))
        assertRejected(CloudCommandValidator.REASON_UNKNOWN_TYPE, validate(command(type = "set_tracking")))
        assertRejected(CloudCommandValidator.REASON_UNKNOWN_TYPE, validate(command(type = null)))
    }

    @Test
    fun unknownPackageIsRejectedAndNeverGuessed() {
        assertRejected(CloudCommandValidator.REASON_UNKNOWN_PACKAGE, validate(command(packageId = "999")))
    }

    @Test
    fun packageIdMustBeAPlainNumber() {
        listOf(null, "", "abc", "LP7", "7.0", "-7", "7 or 8", "1".repeat(19)).forEach {
            assertRejected(CloudCommandValidator.REASON_INVALID_PACKAGE_ID, validate(command(packageId = it)))
        }
    }

    @Test
    fun valueMustBe6To40LettersDigitsOrDashes() {
        listOf(null, "", "12345", "A".repeat(41), "IL 12345678", "IL_12345678", "abc;DROP", "מספר123456").forEach {
            assertRejected(CloudCommandValidator.REASON_INVALID_VALUE, validate(command(value = it)))
        }
        listOf("123456", "A".repeat(40), "il-12-34-56", "RR123456789IL").forEach {
            assertTrue("$it should be accepted", validate(command(value = it)) is CloudCommandDecision.Apply)
        }
    }

    @Test
    fun nothingChangesWhileTheAbilityIsOff() {
        // Switched off on this phone, or no assistant connected.
        assertRejected(CloudCommandValidator.REASON_SENDER_NOT_ALLOWED, validate(command(), allowed = false))
    }
}
