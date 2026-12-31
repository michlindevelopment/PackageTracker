package com.michlind.packagetracker.ui.settings

import androidx.compose.foundation.layout.heightIn
import com.michlind.packagetracker.BuildConfig
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.michlind.packagetracker.data.repository.SmsPluginState
import com.michlind.packagetracker.domain.model.ThemePreference

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onSignInToAliExpress: () -> Unit,
    onOpenAssistant: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val theme by viewModel.theme.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val smsPluginState by viewModel.smsPluginState.collectAsStateWithLifecycle()
    val pluginInstall by viewModel.pluginInstall.collectAsStateWithLifecycle()
    val isAliConnected by viewModel.isAliConnected.collectAsStateWithLifecycle()
    val toShipPages by viewModel.toShipPages.collectAsStateWithLifecycle()
    val shippedPages by viewModel.shippedPages.collectAsStateWithLifecycle()
    val processedPages by viewModel.processedPages.collectAsStateWithLifecycle()
    val notificationsEnabled by viewModel.notificationsEnabled.collectAsStateWithLifecycle()
    val syncOnResumeEnabled by viewModel.syncOnResumeEnabled.collectAsStateWithLifecycle()
    val combinedCardsOpen by viewModel.combinedCardsOpen.collectAsStateWithLifecycle()
    val manualAddShown by viewModel.manualAddShown.collectAsStateWithLifecycle()
    // Debug builds only: looking at the list here does not mark it as seen.
    var showChangelog by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (BuildConfig.DEBUG && showChangelog) {
        com.michlind.packagetracker.ui.home.WhatsNewDialog(
            version = BuildConfig.VERSION_NAME,
            items = com.michlind.packagetracker.ui.changelog.Changelog.ITEMS,
            onDismiss = { showChangelog = false },
            onHighlightAction = {
                showChangelog = false
                onOpenAssistant()
            }
        )
    }
    val mockTrackingEnabled by viewModel.mockTrackingEnabled.collectAsStateWithLifecycle()
    var showBudgetSheet by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    var showDisconnectDialog by remember { mutableStateOf(false) }

    // Re-check connection state every time the screen is shown — the user may
    // have logged in via the import flow since they last visited Settings.
    LaunchedEffect(Unit) {
        viewModel.refreshAliConnection()
    }

    // The helper is installed and granted outside this app, so re-resolve on
    // every resume: the user leaves to fetch it or grant it and comes straight
    // back here expecting the section to have moved on.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshSmsPluginState()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.checkForUpdates()
    }

    if (showBudgetSheet) {
        ImportBudgetSheet(
            initialToShip = toShipPages,
            initialShipped = shippedPages,
            initialProcessed = processedPages,
            onDismiss = { showBudgetSheet = false },
            onConfirm = { newToShip, newShipped, newProcessed ->
                viewModel.setToShipPages(newToShip)
                viewModel.setShippedPages(newShipped)
                viewModel.setProcessedPages(newProcessed)
                showBudgetSheet = false
            }
        )
    }

    if (showDisconnectDialog) {
        AlertDialog(
            onDismissRequest = { showDisconnectDialog = false },
            title = { Text("Disconnect from AliExpress?") },
            text = {
                Text(
                    "This signs you out of AliExpress in the import browser. " +
                        "Already imported packages stay in the app; the next " +
                        "import will ask you to log in again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDisconnectDialog = false
                    viewModel.disconnectFromAliExpress()
                }) {
                    Text("Disconnect", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisconnectDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (updateState is UpdateUiState.NeedsInstallPermission) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissUpdateState() },
            title = { Text("Permission needed") },
            text = {
                Text(
                    "Android needs your OK before Boxi can install updates. " +
                        "Tap Open Settings, enable \"Allow from this source\", " +
                        "then come back and tap Update again."
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.openInstallPermissionSettings() }) {
                    Text("Open settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissUpdateState() }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            SectionTitle("Theme")
            Spacer(Modifier.height(8.dp))
            Column(modifier = Modifier.selectableGroup()) {
                ThemeOption(
                    label = "System default",
                    icon = Icons.Default.PhoneAndroid,
                    selected = theme == ThemePreference.SYSTEM,
                    onSelect = { viewModel.setTheme(ThemePreference.SYSTEM) }
                )
                ThemeOption(
                    label = "Light",
                    icon = Icons.Default.LightMode,
                    selected = theme == ThemePreference.LIGHT,
                    onSelect = { viewModel.setTheme(ThemePreference.LIGHT) }
                )
                ThemeOption(
                    label = "Dark",
                    icon = Icons.Default.DarkMode,
                    selected = theme == ThemePreference.DARK,
                    onSelect = { viewModel.setTheme(ThemePreference.DARK) }
                )
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))

            SectionTitle("Notifications")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Status update notifications",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = "Notify me when a package's tracking status changes, and when it has been waiting at the pickup point for 3 days and for 7 days. Also shortly before AliExpress buyer protection ends.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
                Spacer(Modifier.size(16.dp))
                Switch(
                    checked = notificationsEnabled,
                    onCheckedChange = { viewModel.setNotificationsEnabled(it) }
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { viewModel.sendTestNotification() }) {
                Icon(
                    imageVector = Icons.Default.NotificationsActive,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text("Send test notification")
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))

            SectionTitle("Sync")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sync on app open",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = "Refresh delivery progress every time you open " +
                            "the app or bring it back from the background.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
                Spacer(Modifier.size(16.dp))
                Switch(
                    checked = syncOnResumeEnabled,
                    onCheckedChange = { viewModel.setSyncOnResumeEnabled(it) }
                )
            }

            Spacer(Modifier.height(12.dp))
            CombinedPackagesSetting(
                open = combinedCardsOpen,
                onChange = { viewModel.setCombinedCardsOpen(it) }
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Add packages by hand",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = "Show the + button on the main screen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
                Spacer(Modifier.size(16.dp))
                Switch(
                    checked = manualAddShown,
                    onCheckedChange = { viewModel.setManualAddShown(it) }
                )
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))

            SectionTitle("AliExpress")
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val statusColor = if (isAliConnected)
                    MaterialTheme.colorScheme.primary
                else
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                Icon(
                    imageVector = if (isAliConnected) Icons.Default.CheckCircle
                    else Icons.Default.LinkOff,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (isAliConnected) "Connected" else "Not connected",
                    style = MaterialTheme.typography.bodyMedium,
                    color = statusColor,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (isAliConnected)
                    "Sign out of AliExpress in the import browser. Already " +
                        "imported packages stay; the next import will ask for login."
                else
                    "You're not signed in to AliExpress. Connect to import " +
                        "your orders automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
            Spacer(Modifier.height(12.dp))
            if (!isAliConnected) {
                androidx.compose.material3.Button(onClick = onSignInToAliExpress) {
                    Icon(
                        imageVector = Icons.Default.ShoppingCart,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("Connect to AliExpress")
                }
                Spacer(Modifier.height(8.dp))
            }
            OutlinedButton(
                onClick = { showDisconnectDialog = true },
                enabled = isAliConnected
            ) {
                Icon(
                    imageVector = Icons.Default.LinkOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text("Disconnect from AliExpress")
            }

            Spacer(Modifier.height(20.dp))
            SectionTitle("Import page budgets")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showBudgetSheet = true }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Per-tab page count",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = "Processing: $toShipPages • Processed: $shippedPages • " +
                            "Completed: $processedPages",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                )
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))

            SectionTitle("About")
            Spacer(Modifier.height(8.dp))
            UpdateSection(
                currentVersion = viewModel.currentVersion,
                state = updateState,
                onCheck = { viewModel.checkForUpdates() },
                onUpdate = { viewModel.startUpdate() }
            )

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))

            SmsHelperSection(
                state = smsPluginState,
                installState = pluginInstall,
                onOpenHelper = { viewModel.openSmsHelper() },
                onInstallPlugin = { viewModel.installSmsPlugin() }
            )

            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))

                SectionTitle("Debug")
                Spacer(Modifier.height(8.dp))
                androidx.compose.material3.OutlinedButton(onClick = { showChangelog = true }) {
                    Text("Show changelog")
                }
                Text(
                    text = "Opens the What's New list of this build.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Mock tracking responses",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "Synthesize random Cainiao responses " +
                                "instead of hitting the real API. Use this to " +
                                "exercise the UI without triggering the CAPTCHA.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    }
                    Spacer(Modifier.size(16.dp))
                    Switch(
                        checked = mockTrackingEnabled,
                        onCheckedChange = { viewModel.setMockTrackingEnabled(it) }
                    )
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.seedMockPackages() }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Add mock packages",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "Insert ~12 fake packages (to-ship, " +
                                "in-transit, a combined group, received) for " +
                                "testing tabs, search, sort and grouping.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.removeMockPackages() }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Remove mock packages",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "Delete every package whose name " +
                                "starts with \"Mock — \" or tracking number " +
                                "starts with MOCK.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Explains the companion SMS helper and offers the one action that moves it
 * forward. This lives in Settings rather than in the parcel view because it's a
 * once-ever setup step, and because the SMS tab doesn't exist at all until the
 * helper is installed.
 */
@Composable
private fun SmsHelperSection(
    state: SmsPluginState,
    installState: PluginInstallState,
    onOpenHelper: () -> Unit,
    onInstallPlugin: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.Message,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = "SMS matching",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
    }

    Text(
        text = when (state) {
            SmsPluginState.READY ->
                "Delivery messages are being matched to your parcels. Each " +
                    "parcel has an SMS tab showing the messages that mention it."
            SmsPluginState.NOT_GRANTED ->
                "The plugin is installed but hasn't been given access to your " +
                    "messages yet. Open it and tap Grant SMS access."
            SmsPluginState.NOT_INSTALLED ->
                "Boxi can show the delivery messages your couriers send, " +
                    "matched to the right parcel.\n\n" +
                    "Android won't let an app that's installed outside the Play " +
                    "Store read messages — the install is blocked outright. So " +
                    "the message reading lives in a separate small app, " +
                    "\"Boxi SMS Plugin\" (59 KB). Boxi can ask it for " +
                    "delivery messages without ever touching your inbox " +
                    "itself.\n\n" +
                    "Tap below and Boxi will download and install it for " +
                    "you — Android will ask you to confirm. Afterwards, open " +
                    "the plugin once and allow SMS access.\n\n" +
                    "It's optional. Everything else works without it."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    )

    Spacer(Modifier.height(12.dp))

    when (state) {
        SmsPluginState.READY -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Plugin active",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onOpenHelper) { Text("Open plugin") }
        }

        SmsPluginState.NOT_GRANTED ->
            Button(onClick = onOpenHelper) { Text("Open plugin") }

        SmsPluginState.NOT_INSTALLED -> {
            val downloading = installState as? PluginInstallState.Downloading
            if (downloading != null) {
                LinearProgressIndicator(
                    progress = { downloading.percent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Downloading… ${downloading.percent}%",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                Button(onClick = onInstallPlugin) { Text("Install SMS plugin") }
            }
            (installState as? PluginInstallState.Error)?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun UpdateSection(
    currentVersion: String,
    state: UpdateUiState,
    onCheck: () -> Unit,
    onUpdate: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = Icons.Default.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.size(12.dp))
        Text("Installed version", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.weight(1f))
        Text(
            text = "v$currentVersion",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
    }

    Spacer(Modifier.height(8.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = Icons.Default.CloudDownload,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.size(12.dp))
        Text("Latest on GitHub", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.weight(1f))
        when (state) {
            is UpdateUiState.Checking -> CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp
            )
            is UpdateUiState.UpToDate -> Text(
                text = "v$currentVersion",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            is UpdateUiState.Available -> Text(
                text = "v${state.latestVersion}",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary
            )
            is UpdateUiState.Downloading,
            is UpdateUiState.ReadyToInstall -> { /* covered below */ }
            else -> Text(
                text = "—",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            )
        }
    }

    Spacer(Modifier.height(16.dp))

    when (state) {
        is UpdateUiState.Idle, is UpdateUiState.Error,
        is UpdateUiState.UpToDate, is UpdateUiState.NeedsInstallPermission -> {
            OutlinedButton(
                onClick = onCheck,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.SystemUpdate,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text("Check for updates")
            }
        }
        is UpdateUiState.Checking -> {
            OutlinedButton(
                onClick = {},
                enabled = false,
                modifier = Modifier.fillMaxWidth()
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.size(8.dp))
                Text("Checking…")
            }
        }
        is UpdateUiState.Available -> {
            Button(
                onClick = onUpdate,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text("Update to v${state.latestVersion} (${formatSize(state.sizeBytes)})")
            }
        }
        is UpdateUiState.Downloading -> {
            Column {
                LinearProgressIndicator(
                    progress = { state.percent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Downloading… ${state.percent}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )
            }
        }
        is UpdateUiState.ReadyToInstall -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = "Download complete — finish in the system installer.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }

    if (state is UpdateUiState.Error) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "?"
    val mb = bytes / 1024.0 / 1024.0
    return "%.1f MB".format(mb)
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
}

// Compact stepper: − / count / +. Clamps to 0..100 in the repository.
@Composable
private fun PageBudgetRow(
    label: String,
    value: Int,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
        )
        IconButton(
            onClick = { onChange(value - 1) },
            enabled = value > 0
        ) { Text("−", style = MaterialTheme.typography.titleLarge) }
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        IconButton(
            onClick = { onChange(value + 1) },
            enabled = value < 100
        ) { Text("+", style = MaterialTheme.typography.titleLarge) }
    }
}

// Bottom sheet with three steppers + Confirm. Edits are local; Confirm
// commits all three to the repository, dismiss/cancel discards them.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportBudgetSheet(
    initialToShip: Int,
    initialShipped: Int,
    initialProcessed: Int,
    onDismiss: () -> Unit,
    onConfirm: (toShip: Int, shipped: Int, processed: Int) -> Unit
) {
    var toShip by remember(initialToShip) { mutableIntStateOf(initialToShip) }
    var shipped by remember(initialShipped) { mutableIntStateOf(initialShipped) }
    var processed by remember(initialProcessed) { mutableIntStateOf(initialProcessed) }
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Import page budgets",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "How many \"View more\" clicks per tab during an import. " +
                    "Set to 0 to skip a tab entirely.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
            Spacer(Modifier.height(12.dp))
            PageBudgetRow(
                label = "Processing",
                value = toShip,
                onChange = { toShip = it.coerceIn(0, 100) }
            )
            PageBudgetRow(
                label = "Processed",
                value = shipped,
                onChange = { shipped = it.coerceIn(0, 100) }
            )
            PageBudgetRow(
                label = "Completed",
                value = processed,
                onChange = { processed = it.coerceIn(0, 100) }
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.size(8.dp))
                Button(onClick = { onConfirm(toShip, shipped, processed) }) {
                    Text("Confirm")
                }
            }
        }
    }
}

@Composable
private fun ThemeOption(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected = selected, onClick = null)
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** How combined-package cards start in the list; the chevron on a card still opens or closes it. */
@Composable
fun CombinedPackagesSetting(open: Boolean, onChange: (Boolean) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = "Combined packages", style = MaterialTheme.typography.bodyLarge)
        Text(
            text = "How packages that arrive together start in the list. " +
                "The arrow on a card opens or closes it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
        )
        listOf(false to "Closed", true to "Open, with their items").forEach { (value, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = open == value,
                        role = androidx.compose.ui.semantics.Role.RadioButton,
                        onClick = { onChange(value) }
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                androidx.compose.material3.RadioButton(selected = open == value, onClick = null)
                Spacer(Modifier.size(12.dp))
                Text(text = label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
