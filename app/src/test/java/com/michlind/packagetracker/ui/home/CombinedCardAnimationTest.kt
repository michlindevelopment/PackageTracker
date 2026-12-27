package com.michlind.packagetracker.ui.home

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.ui.preview.samplePackage
import com.michlind.packagetracker.ui.theme.PackageTrackerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The items of a combined card drop straight down from under the header:
 * at every moment of opening and closing the list sits at its final left edge
 * with its full width. Only its height changes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h800dp-xxhdpi")
class CombinedCardAnimationTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var expanded by mutableStateOf(true)

    private fun show() {
        val items = listOf("First item", "Second item", "Third item").mapIndexed { i, name ->
            samplePackage(id = i + 1L, name = name, trackingNumber = "TESTGROUP")
        }
        rule.setContent {
            PackageTrackerTheme(dynamicColor = false) {
                PackageGroupCard(
                    group = PackageGroup("TESTGROUP", items, PackageStatus.IN_TRANSIT, items.first().lastUpdated),
                    onPackageClick = {},
                    modifier = Modifier.fillMaxWidth(),
                    expanded = expanded,
                    onToggleExpanded = { expanded = !expanded }
                )
            }
        }
    }

    /** The box that opens and closes: its width is what a corner animation would shrink. */
    private fun row(): DpRect = rule.onNodeWithTag(COMBINED_ITEMS_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun assertSameColumn(final: DpRect, now: DpRect, moment: String) {
        assertEquals("left edge $moment", final.left.value, now.left.value, 0.5f)
        assertEquals("width $moment", (final.right - final.left).value, (now.right - now.left).value, 0.5f)
    }

    @Test
    fun `rows keep their place and width while the card closes and opens`() {
        expanded = true
        show()
        rule.waitForIdle()
        val final = row()
        assertTrue(final.right - final.left > 100.dp)

        val heights = mutableListOf<Float>()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Hide items").performClick()
        repeat(3) { step ->
            rule.mainClock.advanceTimeBy(75)
            assertSameColumn(final, row(), "closing, step ${step + 1}")
            heights += (row().bottom - row().top).value
        }
        // It really was caught mid-way: the height was shrinking.
        assertTrue("heights $heights", heights.last() < (final.bottom - final.top).value)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText("First item", useUnmergedTree = true).assertDoesNotExist()

        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Show items").performClick()
        // The list is put back on the next frames; then it is caught growing.
        rule.mainClock.advanceTimeUntil(timeoutMillis = 1_000) {
            rule.onAllNodesWithTag(COMBINED_ITEMS_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val opening = mutableListOf<Float>()
        repeat(3) { step ->
            assertSameColumn(final, row(), "opening, step ${step + 1}")
            opening += (row().bottom - row().top).value
            rule.mainClock.advanceTimeBy(50)
        }
        assertTrue("heights $opening", opening.first() < (final.bottom - final.top).value)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertSameColumn(final, row(), "open again")
    }
}
