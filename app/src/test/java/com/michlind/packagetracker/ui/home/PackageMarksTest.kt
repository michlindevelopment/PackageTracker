package com.michlind.packagetracker.ui.home

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import com.michlind.packagetracker.ui.components.LocalShowPackageMarks
import com.michlind.packagetracker.ui.components.PackageCard
import com.michlind.packagetracker.ui.preview.sampleEvent
import com.michlind.packagetracker.ui.preview.samplePackage
import com.michlind.packagetracker.ui.theme.PackageTrackerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shop named on package cards, or the robot on the image: there with an assistant connected, gone without one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class PackageMarksTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val ali = "AliExpress"
    private val status = sampleEvent().description
    private val robot = "Added by your assistant"

    private fun show(assistantConnected: Boolean) = rule.setContent {
        PackageTrackerTheme(dynamicColor = false) {
            CompositionLocalProvider(LocalShowPackageMarks provides assistantConnected) {
                Column {
                    PackageCard(samplePackage(id = 1).copy(externalOrderId = "ali:1"), onClick = {})
                    PackageCard(samplePackage(id = 2).copy(externalOrderId = "assistant:someshop:2"), onClick = {})
                }
            }
        }
    }

    @Test
    fun `with an assistant connected every package shows its shop or the robot`() {
        show(assistantConnected = true)
        rule.onAllNodesWithText(ali).assertCountEquals(1)
        rule.onAllNodesWithText(status).assertCountEquals(0)
        rule.onAllNodesWithContentDescription(robot).assertCountEquals(1)
    }

    @Test
    fun `without an assistant every package shows its latest status and no icon`() {
        show(assistantConnected = false)
        rule.onAllNodesWithText(ali).assertCountEquals(0)
        rule.onAllNodesWithText(status).assertCountEquals(2)
        rule.onAllNodesWithContentDescription(robot).assertCountEquals(0)
    }

    private fun showCombined(vararg orders: String, assistantConnected: Boolean = true) = rule.setContent {
        val items = orders.mapIndexed { i, order ->
            samplePackage(id = i + 1L, trackingNumber = "TRACK1").copy(externalOrderId = order)
        }
        PackageTrackerTheme(dynamicColor = false) {
            CompositionLocalProvider(LocalShowPackageMarks provides assistantConnected) {
                PackageGroupCard(
                    group = PackageGroup("TRACK1", items, items.first().status, items.first().lastUpdated),
                    onPackageClick = {}
                )
            }
        }
    }

    @Test
    fun `a combined card from one shop names it once`() {
        showCombined("ali:1", "ali:2")
        rule.onAllNodesWithText(ali).assertCountEquals(1)
        rule.onAllNodesWithContentDescription(robot).assertCountEquals(0)
    }

    @Test
    fun `a combined card shows the latest status without an assistant`() {
        showCombined("ali:1", "ali:2", assistantConnected = false)
        rule.onAllNodesWithText(status).assertCountEquals(1)
        rule.onAllNodesWithText(ali).assertCountEquals(0)
    }

    @Test
    fun `in a combined card from different shops each item names its own`() {
        showCombined("ali:1", "assistant:ksp:2")
        rule.onAllNodesWithText(ali).assertCountEquals(1)
        rule.onAllNodesWithText("KSP").assertCountEquals(1)
        rule.onAllNodesWithContentDescription(robot).assertCountEquals(1)
    }
}
