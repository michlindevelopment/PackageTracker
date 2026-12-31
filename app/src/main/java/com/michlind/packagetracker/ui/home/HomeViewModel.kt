package com.michlind.packagetracker.ui.home

import android.webkit.CookieManager
import androidx.lifecycle.DefaultLifecycleObserver
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.data.preferences.ChangelogPreferenceRepository
import com.michlind.packagetracker.ui.changelog.Changelog
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.michlind.packagetracker.data.cloudsync.CloudSyncManager
import com.michlind.packagetracker.data.preferences.AliImportPreferenceRepository
import com.michlind.packagetracker.data.preferences.SortPreferenceRepository
import com.michlind.packagetracker.data.preferences.SyncOnResumePreferenceRepository
import com.michlind.packagetracker.data.repository.SmsRepository
import com.michlind.packagetracker.di.CainiaoRateLimitException
import com.michlind.packagetracker.util.AliSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import com.michlind.packagetracker.domain.model.AliImportListing
import com.michlind.packagetracker.domain.BuyerProtection
import com.michlind.packagetracker.domain.model.AliImportMode
import com.michlind.packagetracker.domain.model.AliOrderImport
import com.michlind.packagetracker.domain.model.ImportResult
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.SortMode
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.UpdateCheckResult
import com.michlind.packagetracker.domain.repository.AUTO_REFRESH_MIN_AGE_MS
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.domain.usecase.AddPackageUseCase
import com.michlind.packagetracker.data.updater.AppUpdater
import com.michlind.packagetracker.data.updater.DownloadProgress
import com.michlind.packagetracker.domain.usecase.CheckForUpdateUseCase
import com.michlind.packagetracker.domain.usecase.DeletePackageUseCase
import com.michlind.packagetracker.domain.usecase.GetActivePackagesUseCase
import com.michlind.packagetracker.domain.usecase.GetNotYetSentPackagesUseCase
import com.michlind.packagetracker.domain.usecase.GetReceivedPackagesUseCase
import com.michlind.packagetracker.domain.usecase.ImportAliOrderUseCase
import com.michlind.packagetracker.domain.usecase.MarkAsReceivedUseCase
import com.michlind.packagetracker.domain.usecase.RefreshTrackingNumberUseCase
import com.michlind.packagetracker.ui.aliimport.AliImportBridge
import com.michlind.packagetracker.ui.aliimport.AliImportEvent
import com.michlind.packagetracker.util.RemoteImageDownloader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

data class PackageGroup(
    val trackingNumber: String,
    val packages: List<TrackedPackage>,
    val status: PackageStatus,
    val lastUpdated: Long
) {
    val isMultiple: Boolean get() = packages.size > 1

    // Total items across the group: a multi-item order inside the group
    // counts once per product, not once per order.
    val itemCount: Int get() = packages.sumOf { it.itemCount.coerceAtLeast(1) }

    // Most recent receive time in the group, used to order the Received tab.
    val receivedAt: Long get() = packages.maxOf { it.receivedAt }
    val displayName: String
        get() = if (isMultiple) "Combined package - $itemCount items"
                else packages.first().name.ifBlank { trackingNumber.ifBlank { "Package" } }

    // Best-known journey progress within the group: real `progressRate` if
    // any sub-package has one, otherwise derived from `status.stepIndex`
    // (max stepIndex is 6 → DELIVERED). Used for the "Progress" sort.
    val progress: Float
        get() = packages.maxOf { it.effectiveProgress() }

    // Journey stage of the status shown on the card (0 = order placed …
    // 6 = delivered). Statuses with no stage of their own (exception,
    // unknown) are placed by their progress rate instead of sinking to the
    // bottom.
    // A package the user's assistant added is placed by its simple stage, so
    // every "On the way" one sorts together whatever status was stored.
    val stage: Int
        get() = packages.firstOrNull { it.shownStatus == status }
            ?.let { com.michlind.packagetracker.domain.cloudsync.AssistantStages.sortStep(it) }
            ?: status.stepIndex.takeIf { it >= 0 }
            ?: (progress * 6f).toInt()
}

// Cainiao's progressRate when available; otherwise a coarse rate derived
// from the status step index so packages without a fresh rate still sort
// in a sensible spot relative to packages that have one.
fun TrackedPackage.effectiveProgress(): Float {
    progressRate?.let { return it.coerceIn(0f, 1f) }
    val step = status.stepIndex
    return if (step <= 0) 0f else step / 6f
}

// "Order date" = earliest tracking event time for the package (when the order
// was first recorded by the carrier).
//   - With events: use the earliest event time.
//   - Active without events: use createdAt (order-placement time).
//   - Received without events: createdAt is unreliable for AliExpress imports
//     (legacy buggy fallback inverted the order; new fallback is 0 sentinel),
//     so fall back to lastUpdated instead — that's set by setReceived(now)
//     for manual marks, and 0 for imported-as-received, which lets the DAO's
//     `id DESC` tiebreaker order them by newest-scraped-first.
private fun TrackedPackage.orderDate(): Long =
    events.minOfOrNull { it.time }
        ?: if (isReceived) lastUpdated else createdAt

// Cainiao reports days-in-transit as "26 day(s)" (post tab-cleanup) — strip
// the digits and parse. Missing/unparseable → 0 so the package sorts last
// among same-progress ties.
private fun TrackedPackage.daysInTransitInt(): Int =
    daysInTransit?.filter { it.isDigit() }?.toIntOrNull() ?: 0

private fun List<TrackedPackage>.toUnsortedGroups(): List<PackageGroup> =
    groupBy { it.trackingNumber.ifBlank { it.id.toString() } }
        .entries
        .map { (tn, pkgs) ->
            // Sub-items inside a group: sort alphabetically by name (case-insensitive).
            val sorted = pkgs.sortedBy { it.name.lowercase() }
            PackageGroup(
                trackingNumber = tn,
                packages = sorted,
                status = sorted.maxByOrNull { it.shownStatus.stepIndex.coerceAtLeast(0) }?.shownStatus
                    ?: PackageStatus.UNKNOWN,
                lastUpdated = sorted.maxOf { it.lastUpdated }
            )
        }

private fun List<TrackedPackage>.toGroups(sortMode: SortMode): List<PackageGroup> =
    toUnsortedGroups()
        .let { groups ->
            when (sortMode) {
                SortMode.CLOSEST_TO_DELIVERY ->
                    // Sort by the status shown on the card first, so the list
                    // reads in stage order (all "In Transit" above "Export
                    // Customs" above "Shipped"). Cainiao's progressRate alone
                    // doesn't follow those stages — a "Shipped" parcel can
                    // report a higher rate than one already in transit, which
                    // interleaved the statuses. Within a stage, order by that
                    // rate (falls back to a step-derived rate for packages
                    // without one), then days-in-transit (longer first — the
                    // older shipment is closer to arrival), then orderDate
                    // (newest first). All are stable across syncs unlike
                    // lastUpdated.
                    groups.sortedWith(
                        compareByDescending<PackageGroup> { it.stage }
                            .thenByDescending { it.progress }
                            .thenByDescending { g -> g.packages.maxOf { it.daysInTransitInt() } }
                            .thenByDescending { g -> g.packages.maxOf { it.orderDate() } }
                    )
                SortMode.LAST_SHIPPED ->
                    groups.sortedByDescending { it.packages.maxOf { p -> p.orderDate() } }
                SortMode.FIRST_SHIPPED ->
                    groups.sortedBy { it.packages.minOf { p -> p.orderDate() } }
                SortMode.A_TO_Z ->
                    groups.sortedBy { it.displayName.lowercase() }
            }
        }

// Received tab: the user's sort mode is about journey progress, which means
// nothing once a package has arrived, so this tab is always newest-received
// first. Packages with an unknown receive time (imported already completed)
// fall to the bottom, newest-scraped first.
private fun List<TrackedPackage>.toReceivedGroups(): List<PackageGroup> =
    toUnsortedGroups().sortedWith(
        compareByDescending<PackageGroup> { it.receivedAt }
            .thenByDescending { g -> g.packages.maxOf { it.id } }
    )

private enum class BgImportOutcome { Completed, Skipped, Aborted, Failed }

/**
 * Live progress of the in-flight background AliExpress import — surfaced via
 * BgImportProgressBanner so the user gets "loading orders / loading 'To
 * ship' / N of M imported" feedback while Quick or Full from the Refresh
 * sheet runs.
 */
data class BgImportProgress(
    val statusText: String,
    val total: Int? = null,
    val current: Int = 0,
    val added: Int = 0,
    val upgraded: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val removed: Int = 0
)


/**
 * State of the in-place update kicked off from the home screen's
 * "Update available" dialog. Distinct from Settings' richer UpdateUiState —
 * the dialog never checks or reports "up to date", it only ever acts on an
 * update that's already known to exist.
 */
sealed interface UpdateDownloadState {
    object Idle : UpdateDownloadState
    data class Downloading(val percent: Int) : UpdateDownloadState
    object NeedsInstallPermission : UpdateDownloadState
    data class Error(val message: String) : UpdateDownloadState
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    getActivePackages: GetActivePackagesUseCase,
    getReceivedPackages: GetReceivedPackagesUseCase,
    getNotYetSentPackages: GetNotYetSentPackagesUseCase,
    private val deletePackage: DeletePackageUseCase,
    private val addPackage: AddPackageUseCase,
    private val markAsReceived: MarkAsReceivedUseCase,
    private val refreshTrackingNumber: RefreshTrackingNumberUseCase,
    private val imageDownloader: RemoteImageDownloader,
    private val sortPrefs: SortPreferenceRepository,
    private val repository: PackageRepository,
    private val importOrder: ImportAliOrderUseCase,
    private val importPrefs: AliImportPreferenceRepository,
    private val buyerProtection: com.michlind.packagetracker.data.preferences.BuyerProtectionRepository,
    private val changelogPrefs: ChangelogPreferenceRepository,
    private val syncOnResumePrefs: SyncOnResumePreferenceRepository,
    private val combinedCardsPrefs: com.michlind.packagetracker.data.preferences.CombinedCardsPreferenceRepository,
    private val manualAddPrefs: com.michlind.packagetracker.data.preferences.ManualAddPreferenceRepository,
    private val checkForUpdate: CheckForUpdateUseCase,
    private val appUpdater: AppUpdater,
    private val smsRepository: SmsRepository,
    private val gson: Gson,
    private val cloudSync: CloudSyncManager,
    cloudSyncPrefs: com.michlind.packagetracker.data.preferences.CloudSyncPreferenceRepository
) : ViewModel() {

    /** False in a build without Firebase settings; the side-menu entry is hidden then. */
    val assistantAvailable: Boolean get() = cloudSync.status.value.available
    /** For the side menu: whether an assistant is connected right now. */
    val assistantConnected: StateFlow<Boolean> = cloudSyncPrefs.assistantConnected
    /** For the side menu: "Sign in" is shown only to someone known to be signed out. */
    val signInOffered: StateFlow<Boolean> = cloudSync.status
        .map { it.available && it.accountKnown && it.account == null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val sortMode: StateFlow<SortMode> = sortPrefs.mode

    fun setSortMode(mode: SortMode) { sortPrefs.setMode(mode) }

    val activeGroups: StateFlow<List<PackageGroup>> =
        combine(getActivePackages(), sortMode) { pkgs, mode -> pkgs.toGroups(mode) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val receivedGroups: StateFlow<List<PackageGroup>> =
        getReceivedPackages()
            .map { pkgs -> pkgs.toReceivedGroups() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notYetSentPackages: StateFlow<List<TrackedPackage>> =
        combine(getNotYetSentPackages(), sortMode) { pkgs, mode ->
            // No real "ship date" yet — fall back to createdAt so the time-based
            // modes still produce a stable, sensible order. CLOSEST_TO_DELIVERY
            // also collapses to createdAt since every NOT_YET_SENT package shares
            // the same step.
            when (mode) {
                SortMode.CLOSEST_TO_DELIVERY,
                SortMode.LAST_SHIPPED -> pkgs.sortedByDescending { it.createdAt }
                SortMode.FIRST_SHIPPED -> pkgs.sortedBy { it.createdAt }
                SortMode.A_TO_Z -> pkgs.sortedBy { it.name.lowercase() }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // Tracking numbers currently being refreshed (empty when nothing is in
    // flight). Used by the home screen to animate the matching cards'
    // StatusBadge while their server-side refresh is happening. A sync sends
    // them all in one request, so they all animate together.
    private val _refreshingTrackingNumbers = MutableStateFlow<Set<String>>(emptySet())
    val refreshingTrackingNumbers: StateFlow<Set<String>> =
        _refreshingTrackingNumbers.asStateFlow()

    // True while a status sync runs. Packages without a tracking number have
    // nothing to look up at the carrier, but they are part of the sync (the
    // assistant's requests update them), so their cards animate for this long.
    /** Whether the + button is there (a choice in Settings). */
    val manualAddShown: StateFlow<Boolean> = manualAddPrefs.shown

    // Which combined-package cards show their items (see CombinedCards).
    private val _combinedCards = MutableStateFlow(CombinedCards(combinedCardsPrefs.openByDefault.value))
    val combinedCards: StateFlow<CombinedCards> = _combinedCards.asStateFlow()

    fun toggleCombinedCard(trackingNumber: String) {
        _combinedCards.value = _combinedCards.value.toggled(trackingNumber)
    }

    private val _syncingUntracked = MutableStateFlow(false)
    val syncingUntracked: StateFlow<Boolean> = _syncingUntracked.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // Set to a representative tracking number when Cainiao's bot detection
    // hits — HomeScreen reads this to attach a "Verify" action to the
    // snackbar that opens CaptchaScreen with that tracking number's URL.
    // Cleared once the snackbar is dismissed (via clearError).
    private val _captchaTrackingNumber = MutableStateFlow<String?>(null)
    val captchaTrackingNumber: StateFlow<String?> = _captchaTrackingNumber.asStateFlow()

    // Populated on cold start by checkForUpdate(). When non-null, HomeScreen
    // pops an "Update available" dialog with Update / Later buttons.
    // dismissUpdate() clears it for the rest of this app session — the next
    // cold start re-checks and re-pops if still applicable.
    private val _updateAvailable = MutableStateFlow<UpdateCheckResult.Available?>(null)
    val updateAvailable: StateFlow<UpdateCheckResult.Available?> = _updateAvailable.asStateFlow()

    // Progress of the in-place update started from that dialog's Update button.
    private val _updateDownload = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val updateDownload: StateFlow<UpdateDownloadState> = _updateDownload.asStateFlow()

    // ─── Background AliExpress import (chained after refreshAll) ─────────────
    // Set true while HomeScreen should host the hidden WebView. The WebView's
    // bridge events flow into bgEventChannel below, and one of the on*() funcs
    // settles bgImportOutcome to release the refreshAll() coroutine.
    private val _bgImportActive = MutableStateFlow(false)
    val bgImportActive: StateFlow<Boolean> = _bgImportActive.asStateFlow()

    // Live progress feed for the bg AliExpress import (Quick / Full from
    // the Refresh sheet). Null when no import is in flight; populated and
    // updated in real time while one is.
    private val _bgImportProgress = MutableStateFlow<BgImportProgress?>(null)
    val bgImportProgress: StateFlow<BgImportProgress?> = _bgImportProgress.asStateFlow()

    // Persisted "AliExpress session is gone" state. Initialised from prefs so
    // it's correct on cold launch before any network work. Drives hiding the
    // "Sync packages from AliExpress" option in the Refresh sheet.
    private val _aliDisconnected = MutableStateFlow(importPrefs.aliDisconnected)
    val aliDisconnected: StateFlow<Boolean> = _aliDisconnected.asStateFlow()

    // Controls the reconnect dialog. Visible when disconnected AND not already
    // dismissed for this disconnected episode. "Dismiss" persists, so it stays
    // gone across launches; only reconnecting resets it (so a fresh
    // disconnection later prompts again). The sync option stays hidden either
    // way while disconnected.
    private val _showDisconnectedDialog = MutableStateFlow(
        importPrefs.aliDisconnected && !importPrefs.disconnectDialogDismissed
    )
    val showDisconnectedDialog: StateFlow<Boolean> = _showDisconnectedDialog.asStateFlow()

    fun dismissAliDisconnected() {
        importPrefs.disconnectDialogDismissed = true
        _showDisconnectedDialog.value = false
    }

    // The user chose to reconnect from the dialog. Hide it without recording a
    // dismissal: if the attempt fails the next disconnected sync must prompt
    // again, otherwise a failed reconnect leaves no visible way back.
    fun onReconnectClicked() {
        _showDisconnectedDialog.value = false
    }

    // "What's New" full-screen popup, shown once whenever the version changes
    // (see the version check in init). Content is version-agnostic; the header
    // shows the installed version name.
    val changelogVersion: String = BuildConfig.VERSION_NAME
    val changelogItems: List<Changelog.Item> = Changelog.ITEMS
    private val _showChangelog = MutableStateFlow(false)
    val showChangelog: StateFlow<Boolean> = _showChangelog.asStateFlow()

    fun dismissChangelog() { _showChangelog.value = false }

    private fun setDisconnected(disconnected: Boolean) {
        importPrefs.aliDisconnected = disconnected
        _aliDisconnected.value = disconnected
        if (disconnected) {
            // Show the dialog unless the user already dismissed it this episode.
            _showDisconnectedDialog.value = !importPrefs.disconnectDialogDismissed
        } else {
            // Reconnected — clear the dismissal so the next disconnection nags.
            importPrefs.disconnectDialogDismissed = false
            _showDisconnectedDialog.value = false
        }
    }

    // True if the user has ever connected — either the sticky flag or existing
    // AliExpress-imported packages (covers users upgrading past this build).
    private suspend fun hasEverConnected(): Boolean =
        importPrefs.hasConnectedBefore ||
            withContext(Dispatchers.IO) {
                runCatching { repository.hasAnyAliOrders() }.getOrDefault(false)
            }

    // Cold-launch connection probe. Reads the AliExpress session cookie
    // (`sign=y`, the same signal BgAliImportWebView trusts) WITHOUT loading a
    // page, so a disconnected session is known immediately. Only flags users
    // who connected before; on any error we assume connected so we never
    // false-alarm.
    private fun checkAliConnectionOnLaunch() = viewModelScope.launch {
        if (!hasEverConnected()) return@launch
        // Read the cookie on the main thread — getInstance() may lazily spin up
        // the WebView provider, which prefers the main thread on cold launch.
        val hasSession = runCatching {
            CookieManager.getInstance()
                .getCookie("https://www.aliexpress.com")
                ?.contains("sign=y") == true
        }.getOrDefault(true)
        setDisconnected(!hasSession)
    }

    private val bgEventChannel = Channel<AliImportEvent>(Channel.UNLIMITED)
    val bgBridge = AliImportBridge { event -> bgEventChannel.trySend(event) }

    private var bgImportOutcome: CompletableDeferred<BgImportOutcome>? = null
    // Set by startRefreshChain() before flipping bgImportActive on; the
    // bridge handler reads it to know whether existing packages should have
    // their tracking number overwritten on a change (FullSync) or left alone
    // (Quick).
    @Volatile private var bgImportMode: AliImportMode = AliImportMode.Quick

    // Listing of the current background import (every orderId the scraped
    // tabs showed), captured from the Listing event so the post-import pass
    // can remove To-Ship packages whose order vanished (cancelled). Reset at
    // the start of each import.
    @Volatile private var bgImportListing: AliImportListing? = null

    // Serializes refresh-chain runs so combined methods like
    // fullFetchThenSyncStatus can sequence two phases without their internal
    // state (bgImportActive, _isRefreshing) racing each other. Declared
    // before init because the lifecycle observer registered there fires an
    // immediate ON_START on cold start, which transitively touches the mutex.
    private val refreshMutex = Mutex()

    // App-foreground listener: every time the process moves to STARTED
    // (cold launch + resume from background), pull a fresh carrier status
    // sync. addObserver replays events to bring the observer up to the
    // current state, so on cold start (process already STARTED when the
    // ViewModel is created) we immediately get an ON_START callback —
    // which is exactly what we want for the initial sync.
    private val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            // Honor the user's "sync on app resume" setting — off means the
            // user wants explicit control via the Refresh sheet only.
            if (syncOnResumePrefs.enabled.value) {
                // Automatic, so leave alone anything looked up recently:
                // re-asking Cainiao about every package on every app open
                // is the request volume that gets us a verification wall.
                syncStatus(onlyStale = true)
            }
        }
    }

    init {
        viewModelScope.launch {
            combinedCardsPrefs.openByDefault.collect { open ->
                _combinedCards.value = _combinedCards.value.withDefault(open)
            }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)

        // Detect a lost AliExpress session on cold launch (cookie-only, no
        // network) so the reconnect prompt shows immediately and the sync
        // option hides.
        checkAliConnectionOnLaunch()

        // "What's New" after a version change: show once whenever the
        // installed versionCode differs from the last one we launched. Skipped
        // on a fresh install (last == 0). Record the current version
        // immediately so it only shows once per version.
        run {
            val current = BuildConfig.VERSION_CODE
            val last = changelogPrefs.lastSeenVersionCode
            if (last != 0 && current != last) {
                _showChangelog.value = true
            }
            changelogPrefs.lastSeenVersionCode = current
        }

        // One-shot update check on cold start. Failures are silent — we'd
        // rather not nag the user with a network-error snackbar just because
        // they're offline; the Settings screen has an explicit "Check for
        // updates" button if they want to retry by hand.
        viewModelScope.launch {
            checkForUpdate().getOrNull()?.let { result ->
                if (result is UpdateCheckResult.Available) {
                    _updateAvailable.value = result
                }
            }
        }

        viewModelScope.launch {
            bgEventChannel.consumeAsFlow().collect { event ->
                when (event) {
                    is AliImportEvent.Progress -> {
                        // "Loading orders…" / "Loading 'To ship' orders…"
                        // status text from the JS, mirrored to the banner.
                        _bgImportProgress.value = _bgImportProgress.value
                            ?.copy(statusText = event.message)
                    }
                    is AliImportEvent.Total -> {
                        _bgImportProgress.value = _bgImportProgress.value?.copy(
                            total = event.total,
                            statusText = "Found ${event.total} orders"
                        )
                    }
                    is AliImportEvent.Listing -> {
                        bgImportListing = runCatching {
                            gson.fromJson(event.json, AliImportListing::class.java)
                        }.getOrNull()
                    }
                    is AliImportEvent.Order -> {
                        // Same path as the manual import: parse the JSON and
                        // run it through the use case (which handles ADD /
                        // UPGRADE / SKIP and refreshes the carrier API for new
                        // tracked items inline). Mode controls whether an
                        // already-imported order's TN can be overwritten.
                        val mode = bgImportMode
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                val order = gson.fromJson(event.json, AliOrderImport::class.java)
                                buyerProtection.update {
                                    BuyerProtection.withDate(it, order.orderId, order.protectedUntil) to Unit
                                }
                                importOrder(order, mode)
                            }.getOrElse { ImportResult.FAILED }
                        }
                        _bgImportProgress.value = _bgImportProgress.value?.let { p ->
                            // Orders resolve out of order under the concurrent
                            // tracking-lookup pool, so event.index (the order's
                            // position in the list) arrives non-monotonically.
                            // Count completed orders locally so the banner and
                            // progress bar only ever move forward.
                            val done = (p.current + 1).coerceAtMost(event.total)
                            p.copy(
                                current = done,
                                total = event.total,
                                statusText = "Importing $done / ${event.total}",
                                added = p.added + if (result == ImportResult.ADDED) 1 else 0,
                                upgraded = p.upgraded + if (result == ImportResult.UPGRADED) 1 else 0,
                                skipped = p.skipped + if (result == ImportResult.SKIPPED) 1 else 0,
                                failed = p.failed + if (result == ImportResult.FAILED) 1 else 0,
                                removed = p.removed + if (result == ImportResult.REMOVED) 1 else 0
                            )
                        }
                    }
                    is AliImportEvent.Complete -> {
                        bgImportOutcome?.complete(BgImportOutcome.Completed)
                    }
                    is AliImportEvent.Error -> {
                        bgImportOutcome?.complete(BgImportOutcome.Failed)
                    }
                }
            }
        }
    }

    /**
     * Called by HomeScreen right before injecting ali_import.js into the
     * hidden WebView. Seeds the bridge with the orderIds we already have a
     * tracking number for, plus the per-tab page-budget overrides from user
     * prefs.
     *
     * In FullSync mode the seed is empty, so the JS does the per-order
     * iframe lookup for every order — including ones we've imported before —
     * and the use case sees the latest tracking number AliExpress is willing
     * to report for each. That's how we detect TN changes for already-known
     * orders (slower; intended for the explicit full-sync path).
     */
    suspend fun prepareBgImport() {
        val mode = bgImportMode
        val ids = if (mode == AliImportMode.FullSync) {
            emptySet()
        } else {
            withContext(Dispatchers.IO) {
                runCatching { repository.getImportedAliOrderIdsWithTracking() }
                    .getOrDefault(emptySet())
            }
        }
        bgBridge.knownOrderIdsJson = gson.toJson(ids)
        bgBridge.configOverridesJson = gson.toJson(
            mapOf(
                "toShipMaxPasses" to importPrefs.toShipPages.value,
                "shippedMaxPasses" to importPrefs.shippedPages.value,
                "processedMaxPasses" to importPrefs.processedPages.value,
                "protectionKnownIds" to BuyerProtection.settled(buyerProtection.load(), System.currentTimeMillis())
            )
        )
    }

    fun onBgImportSkipped() { bgImportOutcome?.complete(BgImportOutcome.Skipped) }
    fun onBgImportError() { bgImportOutcome?.complete(BgImportOutcome.Failed) }
    fun onBgImportAborted() { bgImportOutcome?.complete(BgImportOutcome.Aborted) }

    private var lastDeletedPackages: List<TrackedPackage>? = null
    private var pendingPhotoCleanup: Job? = null

    fun deleteGroup(group: PackageGroup) {
        finalizePendingPhotoCleanup()
        lastDeletedPackages = group.packages
        viewModelScope.launch {
            group.packages.forEach { deletePackage(it.id) }
        }
        scheduleDeferredPhotoCleanup(group.packages)
    }

    fun delete(pkg: TrackedPackage) {
        finalizePendingPhotoCleanup()
        lastDeletedPackages = listOf(pkg)
        viewModelScope.launch { deletePackage(pkg.id) }
        scheduleDeferredPhotoCleanup(listOf(pkg))
    }

    fun undoDelete() {
        val pkgs = lastDeletedPackages ?: return
        // Cancel cleanup BEFORE re-adding so the file (still on disk) stays.
        pendingPhotoCleanup?.cancel()
        pendingPhotoCleanup = null
        lastDeletedPackages = null
        viewModelScope.launch {
            pkgs.forEach { addPackage(it) }
        }
    }

    // The delete snackbar uses SnackbarDuration.Short (~4s) plus a dismissal
    // animation. Wait a bit longer to make sure undo had its chance, then
    // delete the underlying image files.
    private fun scheduleDeferredPhotoCleanup(pkgs: List<TrackedPackage>) {
        pendingPhotoCleanup = viewModelScope.launch {
            delay(8_000)
            pkgs.forEach { p -> p.allPhotoUris.forEach { uri -> imageDownloader.delete(uri) } }
            if (lastDeletedPackages === pkgs) lastDeletedPackages = null
            pendingPhotoCleanup = null
        }
    }

    // If a previous deletion's grace window is still open when a new delete
    // arrives, finalize it immediately — its undo affordance just got
    // replaced by the new snackbar.
    private fun finalizePendingPhotoCleanup() {
        val prev = lastDeletedPackages ?: return
        pendingPhotoCleanup?.cancel()
        pendingPhotoCleanup = null
        viewModelScope.launch {
            prev.forEach { p -> p.allPhotoUris.forEach { uri -> imageDownloader.delete(uri) } }
        }
    }

    fun toggleReceived(id: Long, isReceived: Boolean) {
        viewModelScope.launch { markAsReceived(id, isReceived) }
    }

    fun toggleGroupReceived(group: PackageGroup, isReceived: Boolean) {
        viewModelScope.launch {
            group.packages.forEach { markAsReceived(it.id, isReceived) }
        }
    }

    /**
     * (1/3) Carrier status sync only — pulls Cainiao for tracked packages
     * that could still see new events. No AliExpress import at all.
     */
    fun syncStatus(onlyStale: Boolean = false) = viewModelScope.launch {
        runChain(
            mode = AliImportMode.Quick,
            runStatusSync = true,
            runBgImport = false,
            onlyStale = onlyStale
        )
    }

    /**
     * (2/3) Quick fetch — runs a background AliExpress import that *skips
     * orders we've already enriched* (fast). New orders get added, blank
     * tracking numbers get filled in. Does NOT do a broad carrier status
     * refresh; only the targeted post-import refresh for newly-acquired
     * tracking numbers runs.
     */
    fun quickFetch() = viewModelScope.launch {
        runChain(mode = AliImportMode.Quick, runStatusSync = false, runBgImport = true)
    }

    /**
     * (3/3) Full fetch — runs a background AliExpress import that re-reads
     * every order. Same as quickFetch plus: detects tracking-number changes
     * for orders already imported (only for `ali:`-owned orders, so manual
     * edits stay untouched). Like quickFetch, no broad carrier status
     * refresh — only targeted refresh for tracking numbers that changed.
     */
    fun fullFetch() = viewModelScope.launch {
        runChain(mode = AliImportMode.FullSync, runStatusSync = false, runBgImport = true)
    }

    /** quickFetch followed by syncStatus — for the Refresh sheet. */
    fun quickFetchThenSyncStatus() = viewModelScope.launch {
        // Skip Phase 4 in the import pass — the trailing syncStatus refreshes
        // every eligible TN anyway, so the targeted post-import refresh
        // would just hit Cainiao a second time for the same TNs (which is
        // exactly what the rate limiter is trying to avoid).
        runChain(
            AliImportMode.Quick,
            runStatusSync = false,
            runBgImport = true,
            runTargetedRefresh = false
        )
        runChain(AliImportMode.Quick, runStatusSync = true, runBgImport = false)
    }

    /** fullFetch followed by syncStatus — for the Refresh sheet and the
     *  post-login flow. */
    fun fullFetchThenSyncStatus() = viewModelScope.launch {
        runChain(
            AliImportMode.FullSync,
            runStatusSync = false,
            runBgImport = true,
            runTargetedRefresh = false
        )
        runChain(AliImportMode.Quick, runStatusSync = true, runBgImport = false)
    }

    private suspend fun runChain(
        mode: AliImportMode,
        runStatusSync: Boolean,
        runBgImport: Boolean,
        // When true, after the import completes we refresh the carrier
        // status for any TNs that changed during it. Standalone fetches
        // (quickFetch / fullFetch) want this so newly-enriched orders show
        // status immediately. The chained-with-syncStatus variants pass
        // false to avoid a duplicate Cainiao hit — syncStatus's broad
        // refresh covers the changed TNs along with everything else.
        runTargetedRefresh: Boolean = true,
        // Status sync only: skip packages whose last lookup is newer than
        // AUTO_REFRESH_MIN_AGE_MS. Set by the automatic syncs; a sync the
        // user asked for always refreshes everything.
        onlyStale: Boolean = false
    ) {
        refreshMutex.withLock {
            _isRefreshing.value = true
            try {
                // Phase 1 — refresh the carrier-side state for everything
                // that could still see new events: active packages, never the
                // ones in Received. Only syncStatus() runs this; the fetch flows
                // skip it because their interesting work is the AliExpress
                // pull plus a targeted post-import refresh.
                if (runStatusSync) {
                    // Cloud sync, first half (optional; does nothing unless
                    // the user is signed in): apply what the assistant asked
                    // for, so the lookup below covers packages it added.
                    // Never throws and never shows an error here.
                    _syncingUntracked.value = true
                    cloudSync.beforeRefresh()

                    // Query the DB directly rather than reading from
                    // activeGroups.value / receivedGroups.value — on cold
                    // start the StateFlows are still emitting their initial
                    // empty list at the moment ProcessLifecycle ON_START
                    // fires, which would silently make syncStatus a no-op.
                    // getPackagesEligibleForRefresh leaves out received rows.
                    //
                    // Refresh in the same order packages appear on screen:
                    // group by tracking number and sort by the user's current
                    // sortMode so the topmost card is refreshed first. Matters
                    // if Cainiao rate-limits us mid-loop — we want the user's
                    // most-visible packages to have fresh data first.
                    val currentSort = sortMode.value
                    val tnsForRefresh = withContext(Dispatchers.IO) {
                        runCatching {
                            val staleBefore =
                                System.currentTimeMillis() - AUTO_REFRESH_MIN_AGE_MS
                            repository.getPackagesEligibleForRefresh()
                                .filter { !onlyStale || it.lastUpdated < staleBefore }
                                .toGroups(currentSort)
                                .map { it.trackingNumber }
                                .filter { it.isNotBlank() }
                                .distinct()
                        }.getOrDefault(emptyList())
                    }
                    refreshTnsRateLimited(tnsForRefresh)
                    _refreshingTrackingNumbers.value = emptySet()
                    _syncingUntracked.value = false

                    // SMS scan: walk the inbox for matches and cache them.
                    // Includes the user-supplied local-courier TNs (typed in
                    // the Courier tab) on top of the Cainiao TNs, so the
                    // SMS tab catches handover-courier notifications too.
                    // No-ops silently unless the companion SMS plugin is
                    // installed and has been granted READ_SMS.
                    runCatching {
                        val localTns = withContext(Dispatchers.IO) {
                            runCatching { repository.getActiveLocalTrackingNumbers() }
                                .getOrDefault(emptyList())
                        }
                        smsRepository.scanForTrackingNumbers(tnsForRefresh + localTns)
                        // A courier's "waiting for you" SMS moves the package
                        // to Awaiting Pickup when Cainiao never got the scan.
                        withContext(Dispatchers.IO) { repository.applySmsPickupStatus() }
                    }
                }

                if (!runBgImport) return@withLock

                // Phase 2 — snapshot for the post-import diff. Quick mode
                // only cares about packages without a TN yet (blank → set is
                // the only change Quick can produce). Full Sync also has to
                // catch non-blank → different-non-blank, so it captures the
                // current TN of every non-received package.
                val snapshot: Map<Long, String> = withContext(Dispatchers.IO) {
                    runCatching {
                        when (mode) {
                            AliImportMode.Quick ->
                                repository.getBlankTrackingPackageIds()
                                    .associateWith { "" }
                            AliImportMode.FullSync ->
                                repository.getNonReceivedTrackingSnapshot()
                        }
                    }.getOrDefault(emptyMap())
                }

                // Phase 3 — chain a background AliExpress import. HomeScreen
                // mounts a hidden WebView in response to bgImportActive=true.
                // The WebView short-circuits with onBgImportSkipped() if the
                // user isn't logged in; otherwise it injects ali_import.js
                // and our bridge handler walks the order list. Any of the
                // on*() callbacks settles the deferred and releases us here.
                bgImportMode = mode
                bgImportListing = null
                _bgImportProgress.value = BgImportProgress(statusText = "Starting…")
                val deferred = CompletableDeferred<BgImportOutcome>()
                bgImportOutcome = deferred
                _bgImportActive.value = true
                val outcome = withTimeoutOrNull(BG_IMPORT_TIMEOUT_MS) { deferred.await() }
                    ?: BgImportOutcome.Aborted
                _bgImportActive.value = false
                bgImportOutcome = null
                _bgImportProgress.value = null

                // Orders cancelled before shipping drop out of every tab the
                // import scrapes, so no Order event ever arrives for them.
                // Compare our To-Ship packages against the listing and delete
                // the ones AliExpress no longer shows. Only after a Completed
                // import — a partial run proves nothing.
                val listing = bgImportListing
                bgImportListing = null
                if (outcome == BgImportOutcome.Completed && listing != null) {
                    val removedIds = withContext(Dispatchers.IO) {
                        runCatching {
                            importOrder.removeVanishedNotYetSent(
                                seenOrderIds = listing.orderIds.toSet(),
                                processingFullyListed = listing.processingFullyListed
                            )
                        }.getOrDefault(emptyList())
                    }
                    if (removedIds.isNotEmpty()) {
                        _errorMessage.value = if (removedIds.size == 1) {
                            "Removed 1 package cancelled on AliExpress"
                        } else {
                            "Removed ${removedIds.size} packages cancelled on AliExpress"
                        }
                    }
                }

                // Cloud sync (optional): upload a fresh snapshot now that the
                // import is over. A no-op unless an assistant is connected.
                cloudSync.requestSync()

                // Connection bookkeeping. A Completed import means we reached
                // the order list → the user is connected; remember it. A
                // Skipped outcome means AliExpress bounced us to the login page
                // (session gone). Only prompt to reconnect if the user had
                // connected before — either via the persisted flag or because
                // they already have AliExpress-imported packages on file (so
                // existing users upgrading past this build still get prompted).
                when (outcome) {
                    BgImportOutcome.Completed -> {
                        importPrefs.hasConnectedBefore = true
                        if (_aliDisconnected.value) setDisconnected(false)
                    }
                    BgImportOutcome.Skipped -> {
                        // AliExpress bounced us to its login page, so the
                        // server-side session is gone. Drop the leftover
                        // cookies, or the `sign=y` hint keeps claiming we are
                        // signed in and hides every way to reconnect.
                        AliSession.clearSessionCookies()
                        if (hasEverConnected()) {
                            importPrefs.hasConnectedBefore = true
                            setDisconnected(true)
                        }
                    }
                    BgImportOutcome.Aborted -> Unit
                    // Load failure, unreadable orders page or a script error.
                    // Used to be swallowed, leaving the user with a sync that
                    // silently did nothing.
                    BgImportOutcome.Failed -> _errorMessage.value =
                        "Couldn't import from AliExpress. Check your connection and try " +
                            "again. If it keeps failing, disconnect and reconnect in Settings."
                }

                // Phase 4 — only if the import actually completed AND the
                // caller asked for the targeted refresh: refresh each
                // snapshot id whose tracking number changed during the
                // import. Quick mode captured "" for everyone, so any
                // non-blank value in the DB now is a "blank → set" change.
                // Full Sync compares against the real prior TN, so it
                // picks up both blank → set AND set → different-set. The
                // `*ThenSyncStatus` chains pass runTargetedRefresh=false
                // because the trailing syncStatus would otherwise refresh
                // these TNs a second time.
                if (runTargetedRefresh &&
                    outcome == BgImportOutcome.Completed &&
                    snapshot.isNotEmpty()
                ) {
                    val tns = withContext(Dispatchers.IO) {
                        snapshot.entries.mapNotNull { (id, prevTn) ->
                            val current = repository.getPackageById(id)?.trackingNumber
                                .orEmpty()
                            current.takeIf { it.isNotBlank() && it != prevTn }
                        }.distinct()
                    }
                    refreshTnsRateLimited(tns)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _errorMessage.value = "Failed to refresh packages"
            } finally {
                // Cloud sync, second half: upload, then the assistant's
                // photos. Runs on its own, also when the refresh above
                // failed, so the indicator stops without waiting for it.
                if (runStatusSync) cloudSync.afterRefresh()
                _refreshingTrackingNumbers.value = emptySet()
                _syncingUntracked.value = false
                _isRefreshing.value = false
                _bgImportActive.value = false
                _bgImportProgress.value = null
            }
        }
    }

    /**
     * Refreshes all of [tns] with a single Cainiao request (the endpoint
     * takes comma-separated numbers). One request per sync instead of one
     * per package is what keeps us under Cainiao's bot detection, which
     * starts replying with a CAPTCHA HTML page tagged `bxpunish: 1` when it
     * sees too many requests. If that still happens, surface a snackbar so
     * the user understands why sync stopped.
     */
    private suspend fun refreshTnsRateLimited(tns: List<String>) {
        if (tns.isEmpty()) return
        _refreshingTrackingNumbers.value = tns.toSet()
        val result = refreshTrackingNumber(tns)
        _refreshingTrackingNumbers.value = emptySet()
        if (result.exceptionOrNull() is CainiaoRateLimitException) {
            _errorMessage.value = "Cainiao is asking us to verify."
            // Hand a TN to the UI so the captcha WebView can load a real
            // tracking page — the slide puzzle Cainiao serves is the same
            // regardless, but the URL keeps the user oriented and gives a
            // real page to land on after they solve it.
            _captchaTrackingNumber.value = tns.first()
        }
    }

    fun clearError() {
        _errorMessage.value = null
        _captchaTrackingNumber.value = null
    }

    // Set when the user leaves for the Cainiao verification page. The next
    // time Home is resumed the blocked sync is retried automatically, so the
    // user does not have to guess whether the verification took.
    private var captchaRetryPending = false

    fun expectCaptchaRetry() {
        captchaRetryPending = true
    }

    fun onHomeResumed() {
        if (captchaRetryPending) {
            captchaRetryPending = false
            // Pick up where the blocked sync stopped instead of repeating
            // the lookups that had already succeeded before the wall.
            syncStatus(onlyStale = true)
        }
    }

    /**
     * Download the available update and hand it to the installer, without
     * leaving the home screen. This used to bounce the user to Settings to
     * press a second Update button; Settings has nothing extra to offer, it
     * just re-ran the same check and called the same two AppUpdater methods.
     *
     * Install confirmation is the system's own dialog, driven asynchronously
     * by InstallResultReceiver — once launchInstall() returns true our part is
     * done and the popup gets out of the way.
     */
    fun startUpdate() {
        val url = _updateAvailable.value?.downloadUrl ?: return
        if (_updateDownload.value is UpdateDownloadState.Downloading) return
        // "Install unknown apps" is a prerequisite we can't grant ourselves —
        // surface it as its own state so the dialog can offer the shortcut.
        if (!appUpdater.canInstallApks()) {
            _updateDownload.value = UpdateDownloadState.NeedsInstallPermission
            return
        }
        viewModelScope.launch {
            appUpdater.download(url).collect { progress ->
                when (progress) {
                    is DownloadProgress.Progress -> {
                        val percent = if (progress.total > 0) {
                            ((progress.bytesRead * 100) / progress.total).toInt()
                        } else 0
                        _updateDownload.value = UpdateDownloadState.Downloading(percent)
                    }
                    is DownloadProgress.Complete -> {
                        if (appUpdater.launchInstall(progress.file)) {
                            _updateDownload.value = UpdateDownloadState.Idle
                            _updateAvailable.value = null
                        } else {
                            _updateDownload.value = UpdateDownloadState.Error(
                                "Couldn't start the installer. Please try again."
                            )
                        }
                    }
                    is DownloadProgress.Failed ->
                        _updateDownload.value = UpdateDownloadState.Error(progress.message)
                }
            }
        }
    }

    fun openInstallPermissionSettings() {
        appUpdater.openInstallPermissionSettings()
        // They'll come back and tap Update again; don't strand the dialog in
        // the permission state while they're gone.
        _updateDownload.value = UpdateDownloadState.Idle
    }

    fun dismissUpdate() {
        _updateAvailable.value = null
        _updateDownload.value = UpdateDownloadState.Idle
    }

    /** Clears a settled download state (error / permission prompt). No-op mid-download. */
    fun clearUpdateError() {
        if (_updateDownload.value !is UpdateDownloadState.Downloading) {
            _updateDownload.value = UpdateDownloadState.Idle
        }
    }

    override fun onCleared() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver)
        super.onCleared()
    }

    private companion object {
        // Hard cap so a hung WebView (network black-hole, AliExpress redirect
        // loop, etc.) can't pin isRefreshing forever. Manual imports with
        // default page budgets (20/20/1) typically finish well under this.
        const val BG_IMPORT_TIMEOUT_MS = 30L * 60L * 1000L
    }
}
