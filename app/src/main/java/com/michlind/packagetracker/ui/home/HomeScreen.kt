package com.michlind.packagetracker.ui.home

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.filled.ExpandMore
import android.app.Activity
import android.view.WindowManager
import android.webkit.CookieManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.michlind.packagetracker.R
import com.michlind.packagetracker.domain.model.SortMode
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.ui.aliimport.BgAliImportWebView
import com.michlind.packagetracker.domain.model.PackageMark
import com.michlind.packagetracker.domain.model.commonMark
import com.michlind.packagetracker.domain.model.mark
import com.michlind.packagetracker.ui.components.AssistantMark
import com.michlind.packagetracker.ui.components.LocalShowPackageMarks
import com.michlind.packagetracker.ui.components.PackageMarkBadge
import com.michlind.packagetracker.ui.components.StoreLine
import com.michlind.packagetracker.ui.components.StoreOrStatusLine
import com.michlind.packagetracker.ui.components.assistantMarkInset
import com.michlind.packagetracker.ui.components.EmptyState
import com.michlind.packagetracker.ui.components.PackageCard
import com.michlind.packagetracker.ui.components.PackagePhoto
import com.michlind.packagetracker.util.AliSession
import com.michlind.packagetracker.ui.components.StatusBadge
import com.michlind.packagetracker.ui.components.statusLook
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onPackageClick: (Long) -> Unit,
    onOrderClick: (Long) -> Unit,
    onAddClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onSearchClick: () -> Unit = {},
    onStatisticsClick: () -> Unit = {},
    onAssistantClick: () -> Unit = {},
    onSignInClick: () -> Unit = {},
    onSignInToAliExpress: () -> Unit,
    onVerifyCaptcha: (trackingNumber: String) -> Unit,
    refreshAndShowInTransit: Boolean = false,
    onRefreshConsumed: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel()
) {
    val assistantConnected by viewModel.assistantConnected.collectAsStateWithLifecycle()
    val signInOffered by viewModel.signInOffered.collectAsStateWithLifecycle()
    val activeGroups by viewModel.activeGroups.collectAsStateWithLifecycle()
    val receivedGroups by viewModel.receivedGroups.collectAsStateWithLifecycle()
    val notYetSent by viewModel.notYetSentPackages.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val refreshingTns by viewModel.refreshingTrackingNumbers.collectAsStateWithLifecycle()
    val syncingUntracked by viewModel.syncingUntracked.collectAsStateWithLifecycle()
    val combinedCards by viewModel.combinedCards.collectAsStateWithLifecycle()
    val manualAddShown by viewModel.manualAddShown.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val captchaTrackingNumber by viewModel.captchaTrackingNumber.collectAsStateWithLifecycle()
    val updateAvailable by viewModel.updateAvailable.collectAsStateWithLifecycle()
    val updateDownload by viewModel.updateDownload.collectAsStateWithLifecycle()
    val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
    val bgImportActive by viewModel.bgImportActive.collectAsStateWithLifecycle()
    val bgImportProgress by viewModel.bgImportProgress.collectAsStateWithLifecycle()
    val aliDisconnected by viewModel.aliDisconnected.collectAsStateWithLifecycle()
    val showDisconnectedDialog by viewModel.showDisconnectedDialog.collectAsStateWithLifecycle()
    val showChangelog by viewModel.showChangelog.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    val snackbarHostState = remember { SnackbarHostState() }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    // Default to "Active" (page 0) on cold start; rememberPagerState
    // is rememberSaveable internally so it survives Detail navigation.
    val pagerState = rememberPagerState(initialPage = 0) { 2 }

    // Long-press action menu state — single source of truth for both groups and standalone packages
    var actionMenuGroup by remember { mutableStateOf<PackageGroup?>(null) }
    var actionMenuPkg by remember { mutableStateOf<TrackedPackage?>(null) }
    // Picker shown when the FAB is tapped: choose auto-import vs. manual add.
    var showAddOptions by remember { mutableStateOf(false) }
    // Picker shown when the Refresh icon is tapped: choose between just
    // syncing carrier status, a quick AliExpress fetch + sync, or a full
    // re-scan + sync.
    var showRefreshOptions by remember { mutableStateOf(false) }
    // Delete-confirmation state, shown only after the user picks "Delete" from the menu
    var pendingDeleteGroup by remember { mutableStateOf<PackageGroup?>(null) }
    var pendingDeletePkg by remember { mutableStateOf<TrackedPackage?>(null) }
    // Mark-received-confirmation state, shown only after the user picks the toggle option
    var pendingToggleGroup by remember { mutableStateOf<PackageGroup?>(null) }
    var pendingTogglePkg by remember { mutableStateOf<TrackedPackage?>(null) }
    var pendingToggleTarget by remember { mutableStateOf(false) }

    LaunchedEffect(errorMessage, captchaTrackingNumber) {
        val msg = errorMessage ?: return@LaunchedEffect
        // If the error came from Cainiao's bot wall, give the user a way to
        // resolve it: a "Verify" action that opens the captcha WebView.
        // Otherwise it's a plain dismissable error.
        val tn = captchaTrackingNumber
        val result = snackbarHostState.showSnackbar(
            message = msg,
            actionLabel = if (tn != null) "Verify" else null,
            duration = if (tn != null) SnackbarDuration.Long else SnackbarDuration.Short
        )
        if (result == SnackbarResult.ActionPerformed && tn != null) {
            viewModel.expectCaptchaRetry()
            onVerifyCaptcha(tn)
        }
        viewModel.clearError()
    }

    // Coming back from the verification page (or anywhere else) resumes Home;
    // the view model retries the blocked sync if one was waiting on it.
    val homeLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(homeLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) viewModel.onHomeResumed()
        }
        homeLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { homeLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Triggered after AliExpress login completes. Switch to the In Transit
    // tab and run a Full fetch + status sync — the user just signed in, so
    // we want to pull every order (catching tracking-number changes for
    // pre-existing imports) and refresh carrier statuses afterwards. The
    // bg-import banner above the list shows live progress regardless of tab.
    LaunchedEffect(refreshAndShowInTransit) {
        if (refreshAndShowInTransit) {
            pagerState.animateScrollToPage(0)
            viewModel.fullFetchThenSyncStatus()
            onRefreshConsumed()
        }
    }

    val context = LocalContext.current

    // Keep the screen awake while the bg AliExpress import is running —
    // the WebView walks the order list and per-order iframe scrape, which
    // can take a minute or two, and the system will suspend the WebView's
    // JS timers if the screen turns off mid-import.
    DisposableEffect(bgImportActive) {
        val window = (context as? Activity)?.window
        if (bgImportActive) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Update-available popup. Shown on cold launch when GitHub has a newer
    // release than the installed version. "Update" downloads and installs
    // right here — no detour through Settings. "Later" dismisses for this app
    // session; next cold launch re-checks.
    val update = updateAvailable
    if (update != null) {
        val downloading = updateDownload as? UpdateDownloadState.Downloading
        AlertDialog(
            // Not dismissable mid-download: cancelling the dialog wouldn't
            // cancel the transfer, it would just hide it.
            onDismissRequest = { if (downloading == null) viewModel.dismissUpdate() },
            title = { Text("Update available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Version ${update.latestVersion} is available.")
                    if (downloading != null) {
                        LinearProgressIndicator(
                            progress = { downloading.percent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "Downloading… ${downloading.percent}%",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    (updateDownload as? UpdateDownloadState.Error)?.let { error ->
                        Text(
                            error.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.startUpdate() },
                    enabled = downloading == null
                ) {
                    Text(if (updateDownload is UpdateDownloadState.Error) "Retry" else "Update")
                }
            },
            dismissButton = {
                if (downloading == null) {
                    TextButton(onClick = { viewModel.dismissUpdate() }) {
                        Text("Will do it later")
                    }
                }
            }
        )
    }

    // The APK can't be installed until "Install unknown apps" is granted to
    // this app, and that's a system settings toggle we can only deep-link to.
    if (updateDownload is UpdateDownloadState.NeedsInstallPermission) {
        AlertDialog(
            onDismissRequest = { viewModel.clearUpdateError() },
            title = { Text("Allow installing updates") },
            text = {
                Text(
                    "To install updates in place, allow this app to install " +
                        "unknown apps. You'll only need to do this once."
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.openInstallPermissionSettings() }) {
                    Text("Open settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissUpdate() }) { Text("Cancel") }
            }
        )
    }

    // "What's New" full-screen popup, shown once after a version change.
    if (showChangelog && viewModel.changelogItems.isNotEmpty()) {
        WhatsNewDialog(
            version = viewModel.changelogVersion,
            items = viewModel.changelogItems,
            onDismiss = { viewModel.dismissChangelog() },
            // The version was marked as seen when the screen came up.
            onHighlightAction = {
                viewModel.dismissChangelog()
                onAssistantClick()
            }
        )
    }

    // Disconnected-from-AliExpress popup. Shown on cold launch (and after a
    // failed sync) when the session has expired and the user had connected
    // before. Connect routes to the sign-in flow; Dismiss hides it for this
    // session (the sync option stays hidden until reconnected).
    if (showDisconnectedDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissAliDisconnected() },
            title = { Text("Disconnected from AliExpress") },
            text = { Text("Your AliExpress session has expired. Reconnect to sync your orders.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.onReconnectClicked()
                    onSignInToAliExpress()
                }) { Text("Connect") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissAliDisconnected() }) {
                    Text("Dismiss")
                }
            }
        )
    }

    // Action menu — appears on long-press; lets the user choose Delete or toggle received
    if (actionMenuGroup != null || actionMenuPkg != null) {
        val isReceived = actionMenuGroup?.packages?.all { it.isReceived }
            ?: actionMenuPkg?.isReceived
            ?: false
        val toggleLabel = if (isReceived)
            stringResource(R.string.mark_as_not_received)
        else
            stringResource(R.string.mark_as_received)
        val menuTitle = actionMenuGroup?.displayName
            ?: actionMenuPkg?.name?.ifBlank { null }
            ?: actionMenuPkg?.trackingNumber?.ifBlank { null }
            ?: stringResource(R.string.add_package)
        val sheetState = rememberModalBottomSheetState()
        ModalBottomSheet(
            onDismissRequest = {
                actionMenuGroup = null
                actionMenuPkg = null
            },
            sheetState = sheetState
        ) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = menuTitle,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                Spacer(Modifier.height(8.dp))
                BottomSheetActionRow(
                    icon = if (isReceived) Icons.Default.Replay else Icons.Default.CheckCircle,
                    title = toggleLabel,
                    subtitle = if (isReceived) "Move back to In Transit"
                               else "Mark as delivered and move to Received",
                    onClick = {
                        val group = actionMenuGroup
                        val pkg = actionMenuPkg
                        actionMenuGroup = null
                        actionMenuPkg = null
                        pendingToggleTarget = !isReceived
                        if (group != null) pendingToggleGroup = group
                        else pkg?.let { pendingTogglePkg = it }
                    }
                )
                BottomSheetActionRow(
                    icon = Icons.Default.Delete,
                    title = stringResource(R.string.delete),
                    subtitle = "Remove from your list",
                    iconTint = MaterialTheme.colorScheme.error,
                    titleColor = MaterialTheme.colorScheme.error,
                    onClick = {
                        val group = actionMenuGroup
                        val pkg = actionMenuPkg
                        actionMenuGroup = null
                        actionMenuPkg = null
                        if (group != null) pendingDeleteGroup = group
                        else pkg?.let { pendingDeletePkg = it }
                    }
                )
            }
        }
    }

    // Mark-received confirmation dialog — second step after picking the toggle from the action menu
    if (pendingToggleGroup != null || pendingTogglePkg != null) {
        val newState = pendingToggleTarget
        val titleRes = if (newState) R.string.confirm_mark_received_title
                       else R.string.confirm_mark_not_received_title
        val msgRes = if (newState) R.string.confirm_mark_received_message
                     else R.string.confirm_mark_not_received_message
        AlertDialog(
            onDismissRequest = {
                pendingToggleGroup = null
                pendingTogglePkg = null
            },
            title = { Text(stringResource(titleRes)) },
            text = { Text(stringResource(msgRes)) },
            confirmButton = {
                TextButton(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val group = pendingToggleGroup
                    val pkg = pendingTogglePkg
                    pendingToggleGroup = null
                    pendingTogglePkg = null
                    if (group != null) viewModel.toggleGroupReceived(group, newState)
                    else pkg?.let { viewModel.toggleReceived(it.id, newState) }
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (pendingDeleteGroup != null || pendingDeletePkg != null) {
        val count = pendingDeleteGroup?.packages?.size ?: 1
        // Capture string resources here — @Composable scope — before passing to onClick lambdas
        val deletedMsg = if (count > 1) "$count packages deleted" else stringResource(R.string.package_deleted)
        val undoLabel = stringResource(R.string.undo)
        AlertDialog(
            onDismissRequest = {
                pendingDeleteGroup = null
                pendingDeletePkg = null
            },
            title = { Text(if (count > 1) "Delete $count packages?" else "Delete package?") },
            text = { Text(stringResource(R.string.confirm_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val group = pendingDeleteGroup
                    val pkg = pendingDeletePkg
                    pendingDeleteGroup = null
                    pendingDeletePkg = null
                    if (group != null) viewModel.deleteGroup(group) else pkg?.let { viewModel.delete(it) }
                    scope.launch {
                        val result = snackbarHostState.showSnackbar(
                            message = deletedMsg,
                            actionLabel = undoLabel,
                            duration = SnackbarDuration.Short
                        )
                        if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete()
                    }
                }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingDeleteGroup = null
                    pendingDeletePkg = null
                }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showAddOptions) {
        val sheetState = rememberModalBottomSheetState()
        ModalBottomSheet(
            onDismissRequest = { showAddOptions = false },
            sheetState = sheetState
        ) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = stringResource(R.string.add_package),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                Spacer(Modifier.height(8.dp))
                BottomSheetActionRow(
                    icon = Icons.Default.Edit,
                    title = "Add manually",
                    subtitle = "Enter a tracking number yourself",
                    onClick = {
                        showAddOptions = false
                        onAddClick()
                    }
                )
                BottomSheetActionRow(
                    icon = Icons.Default.ShoppingCart,
                    title = "Sign in to AliExpress",
                    subtitle = "Pull your recent orders automatically",
                    onClick = {
                        showAddOptions = false
                        onSignInToAliExpress()
                    }
                )
            }
        }
    }

    if (showRefreshOptions) {
        val sheetState = rememberModalBottomSheetState()
        ModalBottomSheet(
            onDismissRequest = { showRefreshOptions = false },
            sheetState = sheetState
        ) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = "Refresh",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                Spacer(Modifier.height(8.dp))
                BottomSheetActionRow(
                    icon = Icons.Default.Sync,
                    title = "Sync tracking status",
                    subtitle = "Only updates tracking",
                    onClick = {
                        showRefreshOptions = false
                        viewModel.syncStatus()
                    }
                )
                // Quick option hidden for now — kept here (not deleted) so it
                // can be re-enabled later without rewiring the sheet.
                // BottomSheetActionRow(
                //     icon = Icons.Default.Bolt,
                //     title = "Quick",
                //     subtitle = "Pull new AliExpress orders",
                //     onClick = {
                //         showRefreshOptions = false
                //         viewModel.quickFetchThenSyncStatus()
                //     }
                // )
                // While disconnected there is no session to sync with, so the
                // sync row turns into the way back. Hiding it outright left
                // nothing here once the reconnect dialog had been dismissed.
                if (!aliDisconnected) {
                    BottomSheetActionRow(
                        icon = Icons.Default.CloudSync,
                        title = "Sync packages from AliExpress",
                        subtitle = "Import orders and update tracking",
                        onClick = {
                            showRefreshOptions = false
                            viewModel.fullFetchThenSyncStatus()
                        }
                    )
                } else {
                    BottomSheetActionRow(
                        icon = Icons.Default.ShoppingCart,
                        title = "Reconnect to AliExpress",
                        subtitle = "Your session expired. Sign in again to sync orders",
                        onClick = {
                            showRefreshOptions = false
                            onSignInToAliExpress()
                        }
                    )
                }
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            AppDrawerContent(
                currentSort = sortMode,
                onSortSelected = { viewModel.setSortMode(it) },
                onSearch = onSearchClick,
                onStatistics = onStatisticsClick,
                // Hidden in a build without Firebase settings: nothing to open.
                onAssistant = onAssistantClick.takeIf { viewModel.assistantAvailable },
                onSettings = onSettingsClick,
                onClose = { scope.launch { drawerState.close() } },
                assistantConnected = assistantConnected,
                onSignIn = onSignInClick.takeIf { signInOffered }
            )
        }
    ) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                navigationIcon = {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(Icons.Default.Menu, contentDescription = "Menu")
                    }
                },
                actions = {
                    // Hide the refresh icon entirely when the user has no
                    // packages anywhere (To Ship + In Transit + Received all
                    // empty) — there's nothing to sync. Sign-in via the FAB
                    // is the path to bring orders in for the first time.
                    val hasAnyPackages = activeGroups.isNotEmpty() ||
                        receivedGroups.isNotEmpty() ||
                        notYetSent.isNotEmpty()
                    if (hasAnyPackages) {
                        IconButton(
                            onClick = { if (!isRefreshing) showRefreshOptions = true },
                            enabled = !isRefreshing
                        ) {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                            }
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            // Dim and ignore taps while a bg import is running — adding a
            // new package mid-import would race the import's own writes
            // and just confuses the bg-import banner counters.
            if (manualAddShown) {
                FloatingActionButton(
                    modifier = Modifier.alpha(if (bgImportActive) 0.5f else 1f),
                    onClick = onClick@{
                        if (bgImportActive) return@onClick
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        // If the user is already signed in to AliExpress, the
                        // "Sign in" option in the sheet has nothing to offer —
                        // background sync handles new orders automatically. Skip
                        // the sheet and go straight to manual add. Same loose
                        // sign=y heuristic used elsewhere in the app.
                        // A leftover cookie from an expired session must not hide
                        // the sign-in option, so a known disconnect wins.
                        val signedIn = AliSession.hasSessionCookie() && !aliDisconnected
                        if (signedIn) {
                            onAddClick()
                        } else {
                            showAddOptions = true
                        }
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_package))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Box(modifier = Modifier.padding(paddingValues).fillMaxSize()) {
            // Sits behind the Column below — children added later in a Box
            // are drawn on top, so the visible UI stays interactive while
            // this 1×1 alpha-0 WebView quietly runs the import script.
            if (bgImportActive) {
                BgAliImportWebView(
                    bridge = viewModel.bgBridge,
                    onSkipped = viewModel::onBgImportSkipped,
                    onError = viewModel::onBgImportError,
                    onAborted = viewModel::onBgImportAborted,
                    prepare = viewModel::prepareBgImport
                )
            }
        Column(modifier = Modifier.fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = pagerState.currentPage) {
                Tab(
                    selected = pagerState.currentPage == 0,
                    onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
                    text = { Text(stringResource(R.string.tab_in_transit)) }
                )
                Tab(
                    selected = pagerState.currentPage == 1,
                    onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
                    text = { Text(stringResource(R.string.tab_received)) }
                )
            }

            // Cache the last non-null progress so the slide-out animation
            // still has content to render after the chain clears the flow.
            var lastProgress by remember { mutableStateOf<BgImportProgress?>(null) }
            LaunchedEffect(bgImportProgress) {
                bgImportProgress?.let { lastProgress = it }
            }
            AnimatedVisibility(
                visible = bgImportProgress != null,
                enter = expandVertically(
                    expandFrom = Alignment.Top,
                    animationSpec = tween(durationMillis = 240)
                ) + fadeIn(animationSpec = tween(durationMillis = 240)),
                exit = shrinkVertically(
                    shrinkTowards = Alignment.Top,
                    animationSpec = tween(durationMillis = 200)
                ) + fadeOut(animationSpec = tween(durationMillis = 200))
            ) {
                lastProgress?.let { BgImportProgressBanner(it) }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                when (page) {
                    0 -> ActiveList(
                        groups = activeGroups,
                        notYetSent = notYetSent,
                        sortMode = sortMode,
                        onPackageClick = onPackageClick,
                        onOrderClick = onOrderClick,
                        onGroupLongPress = { actionMenuGroup = it },
                        onPackageLongPress = { actionMenuPkg = it },
                        refreshingTrackingNumbers = refreshingTns,
                        syncingUntracked = syncingUntracked,
                        manualAddShown = manualAddShown,
                        combinedCards = combinedCards,
                        onToggleCombined = viewModel::toggleCombinedCard
                    )
                    1 -> GroupList(
                        groups = receivedGroups,
                        emptyIcon = R.drawable.ic_empty_received,
                        emptyTitle = stringResource(R.string.empty_received),
                        emptySubtitle = stringResource(R.string.empty_received_sub),
                        onPackageClick = onPackageClick,
                        onOrderClick = onOrderClick,
                        onLongPress = { actionMenuGroup = it },
                        refreshingTrackingNumbers = refreshingTns,
                        combinedCards = combinedCards,
                        onToggleCombined = viewModel::toggleCombinedCard
                    )
                }
            }
        }
        }
    }
    }
}

@Composable
private fun GroupList(
    groups: List<PackageGroup>,
    emptyIcon: Int,
    emptyTitle: String,
    emptySubtitle: String,
    onPackageClick: (Long) -> Unit,
    onOrderClick: (Long) -> Unit,
    onLongPress: (PackageGroup) -> Unit,
    refreshingTrackingNumbers: Set<String>,
    combinedCards: CombinedCards,
    onToggleCombined: (String) -> Unit
) {
    if (groups.isEmpty()) {
        EmptyState(iconRes = emptyIcon, title = emptyTitle, subtitle = emptySubtitle)
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp)
        ) {
            items(groups, key = { it.trackingNumber }) { group ->
                PackageGroupCard(
                    group = group,
                    onPackageClick = onPackageClick,
                    onOrderClick = onOrderClick,
                    onLongClick = { onLongPress(group) },
                    expanded = combinedCards.isOpen(group.trackingNumber),
                    onToggleExpanded = { onToggleCombined(group.trackingNumber) },
                    isRefreshing = group.trackingNumber in refreshingTrackingNumbers,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .animateItem()
                )
            }
        }
    }
}

// The "Active" tab: in-transit groups merged with the not-yet-sent
// (blank tracking-number) packages. TrackedPackages can't be grouped
// like the others (no tracking number to group by), so the merge happens
// here at the rendering level: two `items` blocks in a single LazyColumn.
// The placement of the to-ship block is sort-aware: with "Newest first"
// (LAST_SHIPPED) the to-ship packages are the newest of all — not even
// shipped yet — so their block goes on top; for every other sort mode
// (oldest first, arriving soonest, A→Z) it sits at the bottom. Ordering
// WITHIN each block already follows the sort mode from the ViewModel.
// The shared EmptyState shows only when BOTH lists are empty.
@Composable
private fun ActiveList(
    groups: List<PackageGroup>,
    notYetSent: List<TrackedPackage>,
    sortMode: SortMode,
    onPackageClick: (Long) -> Unit,
    onOrderClick: (Long) -> Unit,
    onGroupLongPress: (PackageGroup) -> Unit,
    onPackageLongPress: (TrackedPackage) -> Unit,
    refreshingTrackingNumbers: Set<String>,
    syncingUntracked: Boolean,
    manualAddShown: Boolean,
    combinedCards: CombinedCards,
    onToggleCombined: (String) -> Unit
) {
    if (groups.isEmpty() && notYetSent.isEmpty()) {
        EmptyState(
            iconRes = R.drawable.ic_empty_transit,
            title = stringResource(R.string.empty_in_transit),
            subtitle = stringResource(
                if (manualAddShown) R.string.empty_in_transit_sub else R.string.empty_in_transit_sub_no_add
            )
        )
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp)
        ) {
            val notYetSentItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                items(notYetSent, key = { it.id }) { pkg ->
                    PackageCard(
                        pkg = pkg,
                        onClick = { onPackageClick(pkg.id) },
                        onLongClick = { onPackageLongPress(pkg) },
                        isRefreshing = pkg.trackingNumber in refreshingTrackingNumbers,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .animateItem()
                    )
                }
            }
            if (sortMode == SortMode.LAST_SHIPPED) notYetSentItems()
            items(groups, key = { it.trackingNumber }) { group ->
                PackageGroupCard(
                    group = group,
                    onPackageClick = onPackageClick,
                    onOrderClick = onOrderClick,
                    onLongClick = { onGroupLongPress(group) },
                    expanded = combinedCards.isOpen(group.trackingNumber),
                    onToggleExpanded = { onToggleCombined(group.trackingNumber) },
                    isRefreshing = RefreshIndicator.shows(
                        group.trackingNumber, group.packages, refreshingTrackingNumbers, syncingUntracked
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .animateItem()
                )
            }
            if (sortMode != SortMode.LAST_SHIPPED) notYetSentItems()
        }
    }
}

/** The part of a combined card that opens and closes; named for tests. */
const val COMBINED_ITEMS_TAG = "combined-items"

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PackageGroupCard(
    group: PackageGroup,
    onPackageClick: (Long) -> Unit,
    // Tapping one item inside a combined card. The card itself opens the whole
    // combined package; an item opens on its own.
    onOrderClick: (Long) -> Unit = onPackageClick,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    isRefreshing: Boolean = false,
    // Whether the items show. Without [onToggleExpanded] there is no chevron.
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null
) {
    if (!group.isMultiple) {
        PackageCard(
            pkg = group.packages.first(),
            onClick = { onPackageClick(group.packages.first().id) },
            onLongClick = onLongClick,
            isRefreshing = isRefreshing,
            modifier = modifier
        )
        return
    }

    // Flat multi-item card: header matches single PackageCard, then a list of
    // sub-items below with just image + title (status is same across the group).
    val first = group.packages.first()
    // The package the group's status comes from decides the wording.
    val statusLook = (group.packages.firstOrNull { it.shownStatus == group.status } ?: first).statusLook()
    val statusColor = statusLook.color
    val groupMark = group.packages.commonMark()
    val gradient = Brush.linearGradient(
        colors = listOf(
            statusColor.copy(alpha = 0.18f),
            statusColor.copy(alpha = 0.04f)
        ),
        start = Offset(0f, 0f),
        end = Offset(600f, 300f)
    )

    Box(
        modifier = modifier
            .shadow(elevation = 4.dp, shape = RoundedCornerShape(19.dp), clip = false)
            .clip(RoundedCornerShape(19.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .background(gradient)
            // Long-press anywhere on the card outside a sub-row deletes the
            // whole group; sub-rows have their own .clickable for tapping into
            // an individual package.
            .combinedClickable(
                onClick = { onPackageClick(first.id) },
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header — mirrors PackageCard layout. The outer combinedClickable
            // already handles tap → first package, so the header itself
            // doesn't need an extra clickable.
            // Photo stays 82.dp square and is vertically centered. When font
            // scale grows the column grows, the row gets taller, and the photo
            // just sits centered while title pins to top, bottom row to bottom.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(statusColor.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    // Multi-item header always shows the package icon, never a photo —
                    // sub-rows below show each package's individual photo.
                    Icon(
                        imageVector = Icons.Default.Inventory2,
                        contentDescription = null,
                        tint = statusColor.copy(alpha = 0.7f),
                        modifier = Modifier.size(38.dp)
                    )
                    // Count badge overlay
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .background(statusColor, RoundedCornerShape(50))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = group.itemCount.toString(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MaterialTheme.colorScheme.surface,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                    // A shop is named under the title instead.
                    if (groupMark == PackageMark.Assistant && LocalShowPackageMarks.current) {
                        PackageMarkBadge(
                            mark = PackageMark.Assistant,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(assistantMarkInset(22.dp))
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                // Column min-matches the photo's height so a short title still pins
                // to the top and the bottom row to the bottom (aligned with the
                // photo's top and bottom edges); a longer title can grow the column.
                Column(
                    modifier = Modifier.weight(1f).heightIn(min = 82.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = group.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = if (onToggleExpanded != null) 24.dp else 0.dp),
                        lineHeight = 20.sp
                    )
                    StoreOrStatusLine(groupMark, first.lastEvent?.description)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // "Last updated" relative time — hidden for now; keep for future re-enable.
                        // DateUtils.relativeTime(first.lastUpdated)?.let { updated ->
                        //     Text(
                        //         text = updated,
                        //         style = MaterialTheme.typography.labelSmall,
                        //         color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                        //     )
                        // }
                        first.daysInTransit?.let { days ->
                            val n = days.filter { it.isDigit() }
                            Text(
                                text = if (n.isNotEmpty()) "${n}d in transit" else days,
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor.copy(alpha = 0.8f),
                                fontWeight = FontWeight.Medium
                            )
                        } ?: Spacer(Modifier.width(0.dp))
                        StatusBadge(status = group.status, isRefreshing = isRefreshing, look = statusLook)
                    }
                }
            }

            // Sub-items — image + title only, no status
            // The rows drop straight down from under the header at full width
            // and fold back up. Said out loud: the plain AnimatedVisibility
            // grows from the top-left corner.
            androidx.compose.animation.AnimatedVisibility(
                visible = expanded,
                modifier = Modifier.testTag(COMBINED_ITEMS_TAG),
                enter = androidx.compose.animation.expandVertically(expandFrom = Alignment.Top) +
                    androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.shrinkVertically(shrinkTowards = Alignment.Top) +
                    androidx.compose.animation.fadeOut()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f),
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    group.packages.forEach { pkg ->
                        // The header names the shop when all items share it.
                        SubPackageRow(pkg = pkg, showStore = groupMark !is PackageMark.Shop, onClick = { onOrderClick(pkg.id) })
                    }
                }
            }
        }
        if (onToggleExpanded != null) {
            val turn by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                label = "chevron"
            )
            // A full-size touch target in the corner; the arrow itself is small.
            androidx.compose.material3.IconButton(
                onClick = onToggleExpanded,
                modifier = Modifier.align(Alignment.TopEnd).size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Hide items" else "Show items",
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    modifier = Modifier
                        .size(22.dp)
                        .graphicsLayer { rotationZ = turn }
                )
            }
        }
    }
}

@Composable
private fun SubPackageRow(pkg: TrackedPackage, showStore: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(53.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            PackagePhoto(
                pkg = pkg,
                placeholderTint = MaterialTheme.colorScheme.onSurfaceVariant,
                placeholderSize = 26.dp,
                markSize = 18.dp,
                shopMark = false
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = pkg.name.ifBlank { "Package" },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    lineHeight = 16.sp
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (showStore) StoreLine(pkg.mark, Modifier.padding(top = 2.dp))
            if (pkg.isMultiItem) {
                Text(
                    text = "${pkg.itemCount} items",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

// Human-readable labels for the sort modes, shared by the drawer row and the
// sort picker sheet so the two can never drift apart. Every label names what
// ends up at the TOP of the list ("Newest first"), never the ship event itself
// ("Last shipped"), which read ambiguously to users.
private data class SortOption(
    val mode: SortMode,
    val label: String,
    val description: String
)

private val SORT_OPTIONS = listOf(
    SortOption(
        SortMode.CLOSEST_TO_DELIVERY,
        "Arriving soonest",
        "Packages closest to delivery at the top"
    ),
    SortOption(
        SortMode.LAST_SHIPPED,
        "Newest first",
        "Recently shipped packages at the top"
    ),
    SortOption(
        SortMode.FIRST_SHIPPED,
        "Oldest first",
        "Longest-waiting packages at the top"
    ),
    SortOption(
        SortMode.A_TO_Z,
        "Name (A → Z)",
        "Alphabetical by item name"
    )
)

private fun sortLabel(mode: SortMode): String =
    SORT_OPTIONS.firstOrNull { it.mode == mode }?.label ?: SORT_OPTIONS.first().label

// Left navigation drawer opened by the top-bar hamburger: the menu itself is
// [AppDrawerSheet]; this adds the sort picker that "Sort by" opens. Refresh
// stays in the top bar.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppDrawerContent(
    currentSort: SortMode,
    onSortSelected: (SortMode) -> Unit,
    onSearch: () -> Unit,
    onStatistics: () -> Unit,
    onAssistant: (() -> Unit)?,
    onSettings: () -> Unit,
    onClose: () -> Unit,
    assistantConnected: Boolean = false,
    onSignIn: (() -> Unit)? = null
) {
    var showSortPicker by remember { mutableStateOf(false) }
    AppDrawerSheet(
        sortLabel = sortLabel(currentSort),
        assistantConnected = assistantConnected.takeIf { onAssistant != null },
        onSearch = { onClose(); onSearch() },
        onSort = { showSortPicker = true },
        onStatistics = { onClose(); onStatistics() },
        onAssistant = { onClose(); onAssistant?.invoke() },
        onSettings = { onClose(); onSettings() },
        onSignIn = onSignIn?.let { open -> { onClose(); open() } }
    )

    // Single-choice picker for the four sort modes. A bottom sheet (rather than a
    // dialog) keeps every option on one uncramped, thumb-reachable line even at
    // large system font scales, and matches the Add/Refresh sheets elsewhere.
    if (showSortPicker) {
        val sortSheetState = rememberModalBottomSheetState()
        ModalBottomSheet(
            onDismissRequest = { showSortPicker = false },
            sheetState = sortSheetState
        ) {
            // Scrolls so the four two-line rows stay reachable at large font scales.
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    text = "Sort by",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)
                )
                SORT_OPTIONS.forEach { option ->
                    val selected = currentSort == option.mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    onSortSelected(option.mode)
                                    showSortPicker = false
                                }
                            )
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Spacer(Modifier.width(20.dp))
                        // No maxLines: at large font scales the description must
                        // wrap onto extra lines rather than clip.
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = option.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomSheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    iconTint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
    titleColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(28.dp)
        )
        Spacer(Modifier.width(20.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, color = titleColor)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
            )
        }
    }
}

// Full-screen "What's New" popup shown once after an app update. Lists the
// changelog bullets for the installed version with a single dismiss button.
// Badge palette per change kind. Text colour on a matching low-alpha fill so
// each badge reads clearly in both light and dark themes.
private fun changeBadgeColor(kind: com.michlind.packagetracker.ui.changelog.Changelog.Kind): Color =
    when (kind) {
        com.michlind.packagetracker.ui.changelog.Changelog.Kind.NEW -> Color(0xFF1B9E4B)
        com.michlind.packagetracker.ui.changelog.Changelog.Kind.IMPROVEMENT -> Color(0xFF2F6FED)
        com.michlind.packagetracker.ui.changelog.Changelog.Kind.BUGFIX -> Color(0xFFE8710A)
    }

@Composable
private fun ChangeBadge(kind: com.michlind.packagetracker.ui.changelog.Changelog.Kind) {
    val color = changeBadgeColor(kind)
    // Fixed width + centered label so every row's text starts at the same x,
    // regardless of the label ("New" vs "Imp" vs "Fix").
    Box(
        modifier = Modifier
            .width(52.dp)
            .background(color.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
            .padding(vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = kind.label,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
internal fun WhatsNewDialog(
    version: String,
    items: List<com.michlind.packagetracker.ui.changelog.Changelog.Item>,
    onDismiss: () -> Unit,
    // The button on the highlighted card; without it the card has no button.
    onHighlightAction: (() -> Unit)? = null
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        WhatsNewContent(version, items, onDismiss, onHighlightAction)
    }
}

/** The What's New screen itself, without the dialog around it. */
@Composable
internal fun WhatsNewContent(
    version: String,
    items: List<com.michlind.packagetracker.ui.changelog.Changelog.Item>,
    onDismiss: () -> Unit,
    onHighlightAction: (() -> Unit)? = null
) {
    run {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
                Spacer(Modifier.height(40.dp))
                Text(
                    text = "What's New",
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Version $version",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(28.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    items.filter { it.highlight != null }.forEach { item ->
                        WhatsNewHighlight(item, onHighlightAction)
                        Spacer(Modifier.height(24.dp))
                    }
                    items.filter { it.highlight == null }.forEach { item ->
                        Row(
                            modifier = Modifier.padding(bottom = 20.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            ChangeBadge(item.kind)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = item.text,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "Got it",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

/** The big thing of a release: a card with a picture, a title and one line. */
@Composable
private fun WhatsNewHighlight(
    item: com.michlind.packagetracker.ui.changelog.Changelog.Item,
    onAction: (() -> Unit)?
) {
    val highlight = item.highlight ?: return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(modifier = Modifier.size(132.dp)) {
                com.michlind.packagetracker.ui.assistantsetup.AssistantIllustration(
                    art = com.michlind.packagetracker.ui.assistantsetup.AssistantArt.WELCOME,
                    modifier = Modifier.fillMaxSize()
                )
                AssistantMark(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                    size = 36.dp
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChangeBadge(item.kind)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = highlight.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = item.text,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = highlight.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (onAction != null) {
                Spacer(Modifier.height(14.dp))
                androidx.compose.material3.OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(highlight.action) }
            }
        }
    }
}

// Banner shown under the tab row while a Quick / Full sync's AliExpress
// scrape is in progress. Mirrors the manual import overlay's content
// (status text, progress bar, added/upgraded/skipped/failed counters) so
// the user gets the same feedback in the home flow.
@Composable
private fun BgImportProgressBanner(progress: BgImportProgress) {
    androidx.compose.material3.Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp
    ) {
        // Always render the same set of children — spinner+text, progress
        // bar, counters — so the banner has a constant height regardless of
        // which phase we're in. Indeterminate progress while total is
        // unknown; counters show 0 until the first order completes.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = progress.statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            val total = progress.total
            if (total != null && total > 0) {
                LinearProgressIndicator(
                    progress = { (progress.current.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
            ) {
                BgImportCounter("Added", progress.added, MaterialTheme.colorScheme.primary)
                BgImportCounter("Upgraded", progress.upgraded, MaterialTheme.colorScheme.tertiary)
                BgImportCounter("Skipped", progress.skipped, MaterialTheme.colorScheme.onSurfaceVariant)
                BgImportCounter("Failed", progress.failed, MaterialTheme.colorScheme.error)
                if (progress.removed > 0) {
                    BgImportCounter("Removed", progress.removed, MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun BgImportCounter(label: String, value: Int, color: androidx.compose.ui.graphics.Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Text(
            value.toString(),
            style = MaterialTheme.typography.titleSmall,
            color = color,
            fontWeight = FontWeight.Bold
        )
    }
}

@androidx.compose.ui.tooling.preview.PreviewLightDark
@Composable
private fun PackageGroupCardPreview() {
    com.michlind.packagetracker.ui.theme.PackageTrackerTheme(dynamicColor = false) {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val pkgs = listOf(
                com.michlind.packagetracker.ui.preview.samplePackage(
                    id = 1,
                    name = "Headphones",
                    trackingNumber = "CNG00811858377424",
                    status = com.michlind.packagetracker.domain.model.PackageStatus.IN_TRANSIT
                ),
                com.michlind.packagetracker.ui.preview.samplePackage(
                    id = 2,
                    name = "Charging cable",
                    trackingNumber = "CNG00811858377424",
                    status = com.michlind.packagetracker.domain.model.PackageStatus.IN_TRANSIT
                ),
                com.michlind.packagetracker.ui.preview.samplePackage(
                    id = 3,
                    name = "Phone case",
                    trackingNumber = "CNG00811858377424",
                    status = com.michlind.packagetracker.domain.model.PackageStatus.IN_TRANSIT
                )
            )
            PackageGroupCard(
                group = PackageGroup(
                    trackingNumber = pkgs.first().trackingNumber,
                    packages = pkgs,
                    status = pkgs.first().status,
                    lastUpdated = pkgs.maxOf { it.lastUpdated }
                ),
                onPackageClick = {},
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
