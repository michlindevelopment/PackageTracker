package com.michlind.packagetracker.ui.screenshots

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import org.robolectric.Shadows.shadowOf
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.ImageLoader
import coil.test.FakeImageLoaderEngine
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.ui.components.PackageCard
import com.michlind.packagetracker.ui.home.PackageGroup
import com.michlind.packagetracker.ui.home.PackageGroupCard
import com.michlind.packagetracker.ui.preview.samplePackage
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep
import com.michlind.packagetracker.ui.assistantsetup.AssistantOnboarding
import com.michlind.packagetracker.ui.assistantsetup.OnboardingActions
import com.michlind.packagetracker.ui.assistantsetup.OnboardingUi
import com.michlind.packagetracker.ui.theme.PackageTrackerTheme
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the assistant onboarding to PNG files, for looking at. Not a
 * comparison test: it runs only when the environment variable
 * SCREENSHOTS_DIR names a folder, and is skipped otherwise.
 *
 *   SCREENSHOTS_DIR=C:/some/folder ./gradlew :app:testDebugUnitTest --tests "*ScreenshotsTest"
 *
 * Everything shown is made up: no key, no account and no real package.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ScreenshotsTest {

    private val dir: File? = System.getenv("SCREENSHOTS_DIR")?.takeIf { it.isNotBlank() }?.let(::File)

    @Before
    fun setUp() {
        assumeTrue("SCREENSHOTS_DIR is not set", dir != null)
        dir!!.mkdirs()
        System.setProperty("roborazzi.test.record", "true")
    }

    /** One card for each shop with an icon, and one for a shop without. */
    @Composable
    private fun StoreCards(stores: List<String>) = Column(Modifier.padding(12.dp)) {
        stores.forEachIndexed { i, store ->
            PackageCard(
                samplePackage(id = 100L + i, name = store, photoUri = "file:///light.jpg")
                    .copy(externalOrderId = "assistant:order:$i", storeName = store),
                onClick = {}, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
            )
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun storeBadges() {
        val names = com.michlind.packagetracker.domain.model.Store.entries.map { it.displayName } + "Example Shop"
        names.chunked(8).forEachIndexed { page, stores ->
            shoot("stores-light-$page", dark = false) { StoreCards(stores) }
            shoot("stores-dark-$page", dark = true) { StoreCards(stores) }
        }
    }

    private val noActions = OnboardingActions(onClose = {}, onBack = {}, onPrimary = {}, onManage = {})

    private fun ui(step: AssistantSetupStep) = OnboardingUi(
        step = step,
        signedIn = false,
        ready = false,
        busy = false,
        abilities = setOf(AssistantAbility.SET_LOCAL_TRACKING, AssistantAbility.ADD_PACKAGE, AssistantAbility.UPDATE_TRACKING),
        askBeforeAdding = true
    )

    private val pages: List<Pair<String, OnboardingUi>> = listOf(
        "1-meet-your-assistant" to ui(AssistantSetupStep.WELCOME),
        "2-what-may-it-do" to ui(AssistantSetupStep.PERMISSIONS).copy(signedIn = true),
        "2b-getting-ready" to ui(AssistantSetupStep.PREPARING).copy(signedIn = true),
        "2c-getting-ready-failed" to ui(AssistantSetupStep.PREPARING).copy(
            signedIn = true, problem = "It is taking too long. Check your connection and try again."
        ),
        "3-connect-it" to ui(AssistantSetupStep.CONNECT).copy(signedIn = true, ready = true, promptCopied = true),
        "4-all-set" to ui(AssistantSetupStep.DONE).copy(signedIn = true, ready = true)
    )

    private fun shoot(name: String, dark: Boolean, fontScale: Float = 1f, still: Boolean = true, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(density.density, fontScale),
                        // Stills: no animation that never ends.
                        // Photos do not load in that mode, so the cards turn it off.
                        LocalInspectionMode provides still
                    ) {
                        PackageTrackerTheme(darkTheme = dark, dynamicColor = false) {
                            Surface(Modifier.fillMaxSize()) { Box { content() } }
                        }
                    }
                }
            }
            // Let the stand-in photos arrive before the picture is taken.
            repeat(10) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(50)
            }
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                activity.window.decorView.captureRoboImage(File(dir, "$name.png").path)
            }
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun onboardingLight() = pages.forEach { (name, ui) ->
        shoot("onboarding-light-$name", dark = false) { AssistantOnboarding(ui, noActions) }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun onboardingDark() = pages.forEach { (name, ui) ->
        shoot("onboarding-dark-$name", dark = true) { AssistantOnboarding(ui, noActions) }
    }

    // --- Cards with the "added by your assistant" badge ----------------------

    private fun assistantPackage(id: Long, name: String, photo: String?) = samplePackage(
        id = id, name = name, trackingNumber = "TEST$id", status = PackageStatus.IN_TRANSIT, photoUri = photo
    ).copy(externalOrderId = "assistant:exampleshop:$id")

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    private fun fakePhotos() {
        val context = RuntimeEnvironment.getApplication()
        // Flat colours stand in for a light and a dark product photo.
        val engine = FakeImageLoaderEngine.Builder()
            .intercept({ it.toString().contains("light") }, ColorDrawable(0xFFF4F1EA.toInt()))
            .intercept({ it.toString().contains("dark") }, ColorDrawable(0xFF1B1D22.toInt()))
            .intercept({ it.toString().contains("red") }, ColorDrawable(0xFFB4473A.toInt()))
            .intercept({ it.toString().contains("green") }, ColorDrawable(0xFF3D7A57.toInt()))
            .default(ColorDrawable(0xFF8AA4C8.toInt()))
            .build()
        Coil.setImageLoader(ImageLoader.Builder(context)
            .components { add(engine) }
            .dispatcher(kotlinx.coroutines.Dispatchers.Main.immediate)
            .build())
    }

    @Composable
    private fun Cards() {
        Column(modifier = Modifier.padding(vertical = 12.dp)) {
            val cardModifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            PackageCard(assistantPackage(1, "Desk lamp (light photo)", "file:///light.jpg"), onClick = {}, modifier = cardModifier)
            PackageCard(assistantPackage(2, "Coffee beans (dark photo)", "file:///dark.jpg"), onClick = {}, modifier = cardModifier)
            PackageCard(assistantPackage(3, "Wiper blades (no photo)", null), onClick = {}, modifier = cardModifier)
            PackageCard(
                assistantPackage(4, "Six small parts (many items)", "file:///light1.jpg").copy(
                    itemCount = 6,
                    itemPhotoUris = listOf("file:///dark2.jpg", "file:///red3.jpg", "file:///green4.jpg", "file:///light5.jpg")
                ),
                onClick = {}, modifier = cardModifier
            )
            PackageCard(
                samplePackage(id = 5, name = "Headphones (not from the assistant)", trackingNumber = "TEST5", photoUri = "file:///light6.jpg"),
                onClick = {}, modifier = cardModifier
            )
            // Two packages under one tracking number: the group card and its rows.
            val grouped = listOf(
                assistantPackage(6, "Phone case (group, from the assistant)", "file:///dark7.jpg"),
                samplePackage(id = 7, name = "Screen protector (group)", trackingNumber = "TEST6", photoUri = "file:///light8.jpg")
            ).map { it.copy(trackingNumber = "TESTGROUP") }
            PackageGroupCard(
                group = PackageGroup("TESTGROUP", grouped, PackageStatus.IN_TRANSIT, grouped.first().lastUpdated),
                onPackageClick = {}, modifier = cardModifier
            )
        }
    }

    // --- What's New with the highlighted card -------------------------------

    @Composable
    private fun WhatsNew() {
        com.michlind.packagetracker.ui.home.WhatsNewContent(
            version = "1.4.6",
            items = com.michlind.packagetracker.ui.changelog.Changelog.ITEMS,
            onDismiss = {},
            onHighlightAction = {}
        )
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun whatsNewLight() = shoot("whats-new-light", dark = false) { WhatsNew() }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun whatsNewDark() = shoot("whats-new-dark", dark = true) { WhatsNew() }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun whatsNewSmallScreenLargeFont() =
        shoot("whats-new-small-largefont", dark = false, fontScale = 1.5f) { WhatsNew() }

    // --- The side menu -------------------------------------------------------

    @Composable
    private fun Drawer(signedOut: Boolean = false) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f))) {
            com.michlind.packagetracker.ui.home.AppDrawerContent(
                currentSort = com.michlind.packagetracker.domain.model.SortMode.entries.first(),
                onSortSelected = {},
                onSearch = {},
                onStatistics = {},
                onAssistant = {},
                onSettings = {},
                onClose = {},
                assistantConnected = !signedOut,
                onSignIn = if (signedOut) ({}) else null
            )
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun drawerSignedOut() {
        shoot("drawer-signed-out-light", dark = false) { Drawer(signedOut = true) }
        shoot("drawer-signed-out-dark", dark = true) { Drawer(signedOut = true) }
    }

    // --- Statistics -----------------------------------------------------------

    @Test
    @Config(qualifiers = "w411dp-h2400dp-xhdpi")
    fun statistics() {
        val state = com.michlind.packagetracker.ui.statistics.StatsUiState(
            isLoading = false, totalCount = 103, receivedCount = 90, inProgressCount = 13, totalItems = 120, storeCount = 4,
            statusCounts = listOf(PackageStatus.DELIVERED to 90, PackageStatus.IN_TRANSIT to 13),
            currencyToken = "₪", pricedOrders = 95, spentTotal = 4210.5, spentThisMonth = 310.0, spentLastMonth = 250.0,
            aliSpentTotal = 3010.5, aliSpentThisMonth = 110.0, otherSpentTotal = 1200.0, otherSpentThisMonth = 200.0,
            otherUnpricedOrders = 8, ordersThisMonth = 6, averageOrderValue = 44.3,
            topStores = listOf(
                com.michlind.packagetracker.ui.statistics.StoreStat("AliExpress", com.michlind.packagetracker.domain.model.Store.ALIEXPRESS, 91, 3010.5),
                com.michlind.packagetracker.ui.statistics.StoreStat("Amazon", com.michlind.packagetracker.domain.model.Store.AMAZON, 3, 900.0),
                com.michlind.packagetracker.ui.statistics.StoreStat("KSP", com.michlind.packagetracker.domain.model.Store.KSP, 1, 300.0),
                com.michlind.packagetracker.ui.statistics.StoreStat("Corner shop", null, 2, 0.0)
            )
        )
        shoot("statistics-dark", dark = true) {
            com.michlind.packagetracker.ui.statistics.StatisticsPage(state = state, onBack = {})
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h900dp-xhdpi")
    fun statisticsMonthOpen() {
        val names = listOf("Phone Case" to com.michlind.packagetracker.domain.model.Store.ALIEXPRESS, "Coffee Grinder" to com.michlind.packagetracker.domain.model.Store.AMAZON, "Wooden Toy" to null)
        val state = com.michlind.packagetracker.ui.statistics.StatsUiState(
            isLoading = false, totalCount = 3, currencyToken = "₪", pricedOrders = 2,
            spentPerMonth = listOf("Jul", "Aug", "Sep", "Oct", "Nov", "Dec").mapIndexed { i, label ->
                com.michlind.packagetracker.ui.statistics.SpendMonth(label, 80.0 + i * 40, names.map { (name, store) ->
                    com.michlind.packagetracker.ui.statistics.MonthOrder(name, store?.displayName ?: "Corner Shop", store, if (store == null) null else 60.0 + i, "₪")
                })
            }
        )
        shoot("statistics-month-dark", dark = true) {
            Column(Modifier.padding(16.dp)) { com.michlind.packagetracker.ui.statistics.SpentPerMonthCard(state, initiallyOpen = 1) }
        }
    }

    // --- Google sign-in -----------------------------------------------------

    @Composable
    private fun SignIn(restored: Int? = null) = com.michlind.packagetracker.ui.signin.SignInPage(
        signedIn = restored != null,
        email = "someone@example.com",
        result = restored?.let { com.michlind.packagetracker.data.cloudsync.SignInResult(it, backupRead = true) },
        busy = false,
        assistantConnected = false,
        onSignIn = {}, onOpenAssistant = {}, onBack = {}
    )

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun signInPage() {
        shoot("sign-in-light", dark = false) { SignIn() }
        shoot("sign-in-dark", dark = true) { SignIn() }
        shoot("sign-in-done", dark = true) { SignIn(restored = 103) }
        shoot("setup-without-sign-in", dark = true) {
            AssistantOnboarding(ui(AssistantSetupStep.PERMISSIONS).copy(signedIn = true, signInSkipped = true), noActions)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun signInPageSmallScreenLargeFont() = shoot("sign-in-small-largefont", dark = false, fontScale = 1.5f) { SignIn() }

    private val drawerName get() = System.getenv("DRAWER_NAME") ?: "drawer"

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun drawerLight() = shoot("$drawerName-light", dark = false) { Drawer() }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun drawerDark() = shoot("$drawerName-dark", dark = true) { Drawer() }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun drawerSmallScreenLargeFont() =
        shoot("$drawerName-small-largefont", dark = false, fontScale = 1.5f) { Drawer() }

    // --- Combined packages: closed and open, and the setting ----------------

    @Composable
    private fun CombinedCardsSample() {
        val cardModifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        val items = listOf(
            assistantPackage(11, "Phone case", "file:///dark11.jpg"),
            samplePackage(id = 12, name = "Screen protector", trackingNumber = "T", photoUri = "file:///light12.jpg"),
            samplePackage(id = 13, name = "Charging cable", trackingNumber = "T", photoUri = "file:///green13.jpg")
        ).map { it.copy(trackingNumber = "TESTGROUP") }
        val group = PackageGroup("TESTGROUP", items, PackageStatus.IN_TRANSIT, items.first().lastUpdated)
        Column(modifier = Modifier.padding(vertical = 12.dp)) {
            PackageGroupCard(group = group, onPackageClick = {}, modifier = cardModifier, expanded = false, onToggleExpanded = {})
            PackageGroupCard(group = group, onPackageClick = {}, modifier = cardModifier, expanded = true, onToggleExpanded = {})
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                com.michlind.packagetracker.ui.settings.CombinedPackagesSetting(open = false, onChange = {})
            }
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h800dp-xxhdpi")
    fun combinedLight() {
        fakePhotos()
        shoot("combined-packages-light", dark = false, still = false) { CombinedCardsSample() }
    }

    @Test
    @Config(qualifiers = "w411dp-h800dp-xxhdpi")
    fun combinedDark() {
        fakePhotos()
        shoot("combined-packages-dark", dark = true, still = false) { CombinedCardsSample() }
    }

    // --- Store names, and the combined card next to a normal one -------------

    @Composable
    private fun StoreLineCards() {
        val cardModifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        fun ali(id: Long, name: String, photo: String) =
            samplePackage(id = id, name = name, trackingNumber = "T$id", photoUri = photo).copy(externalOrderId = "ali:$id")
        fun group(vararg items: com.michlind.packagetracker.domain.model.TrackedPackage) =
            PackageGroup("G", items.map { it.copy(trackingNumber = "G") }, items.first().status, items.first().lastUpdated)
        val ali = group(ali(2, "Phone case", "file:///dark.jpg"), ali(3, "Screen protector", "file:///green.jpg"))
        val mixed = group(
            ali(4, "Charging cable", "file:///red.jpg"),
            assistantPackage(5, "Desk lamp", "file:///light.jpg").copy(storeName = "Amazon")
        )
        Column(modifier = Modifier.padding(vertical = 12.dp)) {
            PackageCard(ali(1, "Bicycle light with a long name that needs two whole lines", "file:///red.jpg"), onClick = {}, modifier = cardModifier)
            PackageGroupCard(group = ali, onPackageClick = {}, modifier = cardModifier, expanded = false, onToggleExpanded = {})
            PackageCard(assistantPackage(6, "Coffee beans", "file:///dark.jpg").copy(storeName = "Amazon"), onClick = {}, modifier = cardModifier)
            PackageCard(assistantPackage(7, "From a shop without an icon", "file:///light.jpg"), onClick = {}, modifier = cardModifier)
            PackageGroupCard(group = mixed, onPackageClick = {}, modifier = cardModifier, onToggleExpanded = {})
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun storeLines() {
        fakePhotos()
        shoot("store-lines-light", dark = false, still = false) { StoreLineCards() }
        shoot("store-lines-dark", dark = true, still = false) { StoreLineCards() }
    }

    @Test
    @Config(qualifiers = "w411dp-h1100dp-xxhdpi")
    fun cardsLight() {
        fakePhotos()
        shoot("cards-assistant-badge-light", dark = false, still = false) { Cards() }
    }

    @Test
    @Config(qualifiers = "w411dp-h1100dp-xxhdpi")
    fun cardsDark() {
        fakePhotos()
        shoot("cards-assistant-badge-dark", dark = true, still = false) { Cards() }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun onboardingSmallScreenLargeFont() = pages.forEach { (name, ui) ->
        shoot("onboarding-small-largefont-$name", dark = false, fontScale = 1.5f) { AssistantOnboarding(ui, noActions) }
    }
}
