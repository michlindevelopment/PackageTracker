package com.michlind.packagetracker.ui.home

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import com.michlind.packagetracker.ui.components.LocalShowPackageMarks
import com.michlind.packagetracker.ui.components.PackageCard
import com.michlind.packagetracker.ui.preview.samplePackage
import com.michlind.packagetracker.ui.theme.PackageTrackerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The badges on package images: there with an assistant connected, gone without one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class PackageMarksTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val ali = "Bought from AliExpress"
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
        rule.onAllNodesWithContentDescription(ali).assertCountEquals(1)
        rule.onAllNodesWithContentDescription(robot).assertCountEquals(1)
    }

    @Test
    fun `without an assistant no package shows any icon`() {
        show(assistantConnected = false)
        rule.onAllNodesWithContentDescription(ali).assertCountEquals(0)
        rule.onAllNodesWithContentDescription(robot).assertCountEquals(0)
    }
}
