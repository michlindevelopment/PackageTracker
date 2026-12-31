package com.michlind.packagetracker.data.cloudsync

import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.data.preferences.CloudSyncPreferenceRepository
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantCopyPolicy
import com.michlind.packagetracker.domain.cloudsync.AssistantFirstSync
import com.michlind.packagetracker.domain.cloudsync.AssistantReadBack
import com.michlind.packagetracker.domain.cloudsync.AssistantPackageMode
import com.michlind.packagetracker.domain.cloudsync.AssistantKey
import com.michlind.packagetracker.domain.cloudsync.AssistantLinkFields
import com.michlind.packagetracker.domain.cloudsync.AssistantPromptBuilder
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep
import com.michlind.packagetracker.domain.cloudsync.CloudSyncPolicy
import com.michlind.packagetracker.domain.cloudsync.PackageBackup
import com.michlind.packagetracker.domain.cloudsync.PackageChangeNotifier
import com.michlind.packagetracker.domain.cloudsync.PackageSnapshotBuilder
import com.michlind.packagetracker.domain.model.isMock
import com.michlind.packagetracker.domain.repository.PackageRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

data class CloudSyncStatus(
    /** False when the build has no Firebase project; the feature is then inert. */
    val available: Boolean,
    val account: CloudAccount? = null,
    /** False until the account was looked up once; [account] says nothing before that. */
    val accountKnown: Boolean = false,
    val syncing: Boolean = false,
    /** One line: the step that failed and its error code. Null after a clean sync. */
    val lastError: String? = null,
    /** Full text of that failure for "Copy details". No secrets, no package data. */
    val lastErrorDetails: String? = null
)

/** What signing in did for the packages on this phone. */
data class SignInResult(
    /** Packages that came back from the backup. */
    val restored: Int,
    /** False when the backup could not be read yet; the next refresh tries again. */
    val backupRead: Boolean
)

/**
 * Optional Cloud sync, for a user who signed in with Google. It backs up all
 * packages and brings them back after a reinstall ([PackageBackup]). With an
 * assistant connected it also uploads a compact snapshot for that assistant to
 * read, and has [AssistantCommandProcessor] carry out the changes it may ask for.
 *
 * There is one sync, the app's own refresh: [beforeRefresh] reads the
 * assistant's requests, the caller looks up tracking, [afterRefresh] uploads.
 * Changes in between are uploaded a few seconds after they happen.
 *
 * Nothing is uploaded unless the build is configured and the user is signed
 * in; what is uploaded then is up to [CloudSyncPolicy]. No failure in here may reach the callers: package refresh and
 * import must behave the same whether or not the cloud answers.
 */
@Singleton
class CloudSyncManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: FirebaseCloudStore,
    private val prefs: CloudSyncPreferenceRepository,
    private val repository: PackageRepository,
    private val notifier: PackageChangeNotifier,
    private val assistantCommands: AssistantCommandProcessor,
    private val linkReader: AssistantLinkReader
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _status = MutableStateFlow(CloudSyncStatus(available = store.isConfigured))
    val status: StateFlow<CloudSyncStatus> = _status.asStateFlow()

    // Change count that the last successful upload already covers.
    @Volatile private var uploadedVersion = -1L
    @Volatile private var started = false
    // What went wrong in each half of the last sync, null when it went well.
    @Volatile private var commandsFailure: CloudSyncFailure? = null
    @Volatile private var uploadFailure: CloudSyncFailure? = null
    @Volatile private var backupFailure: CloudSyncFailure? = null

    init {
        // An assistant connected the old way has no access any more: show
        // the owner the step that gives it a key.
        if (prefs.hasLegacyAssistant() && !prefs.assistantConnected.value) announceMigration()
        forgetLegacySwitchIfConnected()
    }

    /**
     * Start watching for package changes. A burst of writes (an import adds
     * dozens of rows) becomes a single upload once things are quiet.
     */
    @OptIn(FlowPreview::class)
    fun start() {
        if (started || !store.isConfigured) return
        started = true
        scope.launch {
            notifier.version.drop(1).debounce(DEBOUNCE_MS).collect { version ->
                if (version != uploadedVersion) upload()
            }
        }
    }

    /** Ask for an upload soon, even if no package row changed. */
    fun requestSync() = notifier.notifyChanged()

    /** Reads the signed-in account; the first call initialises Firebase. */
    suspend fun refreshAccount() {
        if (!store.isConfigured) return
        val account = withContext(Dispatchers.IO) { runCatching { store.currentAccount() }.getOrNull() }
        setAccount(account)
    }

    private fun setAccount(account: CloudAccount?) = _status.update { it.copy(account = account, accountKnown = true) }

    /**
     * First half of a refresh, to call before tracking is looked up: takes
     * over what the cloud says about the connection and carries out the
     * requests the assistant left, so the lookup that follows already covers
     * the packages it added. Never throws (except for cancellation), and what
     * went wrong is shown on the Personal Assistant page only.
     */
    suspend fun beforeRefresh() {
        if (!store.isConfigured) return
        try {
            withContext(Dispatchers.IO) {
                // The pictures of an earlier refresh may still hold the lock.
                // The caller is a refresh the user is watching, so do not
                // queue behind them: the requests are read at the next refresh.
                if (withTimeoutOrNull(LOCK_WAIT_MS) { mutex.lock() } == null) {
                    Log.i(TAG, "busy, requests are read at the next refresh")
                    return@withContext
                }
                try {
                    readCloud()
                } finally {
                    mutex.unlock()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "before refresh failed: ${e.javaClass.simpleName}")
        }
    }

    // Call with the mutex held.
    private suspend fun readCloud() {
        val account = runCatching { store.currentAccount() }.getOrNull()
        setAccount(account)
        if (!CloudSyncPolicy.shouldReadCloud(signedIn = account != null) || account == null) return
        _status.update { it.copy(syncing = true) }
        try {
            reconcile(account.uid)
            prefs.assistantKey()?.let { assistantCommands.process(it) }
            commandsFailure = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "processing commands failed: ${e.javaClass.simpleName}")
            commandsFailure = CloudSyncFailure.of(CloudSyncFailure.STEP_COMMANDS, e)
        } finally {
            publish(syncing = false)
        }
    }

    /**
     * Second half of a refresh, to call when tracking has been looked up
     * (also when that failed): uploads a fresh snapshot, then fetches the
     * pictures the assistant's requests asked for. Returns at once; the work
     * goes on here, so the caller's progress indicator can stop. A caller
     * that may be shut down when it returns (the background worker) can wait
     * for the returned job.
     */
    fun afterRefresh(): Job = scope.launch {
        if (!store.isConfigured) return@launch
        try {
            upload()
            // Slow, so last: nothing waits for the pictures.
            mutex.withLock {
                val key = uploadKey() ?: return@withLock
                assistantCommands.fetchPendingPhotos(key)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetching photos failed: ${e.javaClass.simpleName}")
        }
    }

    // The connected assistant's key when a snapshot may be uploaded, else null.
    private fun uploadKey(): String? {
        val signedIn = runCatching { store.currentAccount() }.getOrNull() != null
        val key = if (signedIn) prefs.assistantKey() else null
        return key.takeIf { CloudSyncPolicy.shouldUpload(signedIn = signedIn, hasKey = it != null) }
    }

    // Both halves of a sync report here; the upload's failure is shown first.
    private fun publish(syncing: Boolean) {
        val failure = uploadFailure ?: backupFailure ?: commandsFailure
        _status.update {
            it.copy(syncing = syncing, lastError = failure?.summary, lastErrorDetails = failure?.details)
        }
    }

    private fun clearFailures() {
        commandsFailure = null
        uploadFailure = null
        backupFailure = null
        publish(syncing = false)
    }

    /**
     * Puts this account's backup on the phone, once per install and account.
     * Safe to repeat after a failure halfway: what is there already is not
     * added again. Returns how many packages came back. Call with the mutex held.
     */
    private suspend fun restoreBackup(uid: String): Int {
        if (prefs.isBackupRestored(uid)) return 0
        val saved = store.readBackup(uid)?.let { PackageBackup.decode(it) }.orEmpty()
        val merge = PackageBackup.merge(repository.getAllPackages(), saved)
        var added = 0
        for (pkg in merge.add) {
            // An AliExpress import may be running and have added it by now.
            if (pkg.externalOrderId?.let { repository.getByExternalOrderId(it) } != null) continue
            repository.addPackage(pkg)
            added++
        }
        merge.update.forEach { repository.updatePackage(it) }
        prefs.forgetBackup()
        prefs.setBackupRestored(uid)
        return added
    }

    /**
     * Saves all packages for a reinstall, if anything changed since the last
     * time. The existing backup is read first on a phone that has not done so
     * yet; if that fails nothing is saved. Call with the mutex held. Never
     * throws (except for cancellation).
     */
    private suspend fun backUp(uid: String) {
        if (!prefs.backupEnabled.value) return
        _status.update { it.copy(syncing = true) }
        var packageCount = -1
        var bytes = -1
        try {
            restoreBackup(uid)
            val packages = repository.getAllPackages().filterNot { it.isMock }
            packageCount = packages.size
            if (CloudSyncPolicy.shouldBackUp(
                    signedIn = true,
                    enabled = prefs.backupEnabled.value,
                    restored = prefs.isBackupRestored(uid),
                    packageCount = packages.size
                )
            ) {
                val fingerprint = PackageBackup.fingerprint(packages)
                if (fingerprint != prefs.backupFingerprint()) {
                    val data = PackageBackup.encode(packages)
                    bytes = data.size
                    store.writeBackup(uid, data, packages.size, BuildConfig.VERSION_NAME)
                }
                prefs.setBackedUp(fingerprint, System.currentTimeMillis())
            }
            backupFailure = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "backup failed: ${e.javaClass.simpleName}")
            backupFailure = CloudSyncFailure.of(
                CloudSyncFailure.STEP_BACKUP,
                e,
                mapOf("Packages" to packageCount, "Backup size (bytes)" to bytes)
            )
        } finally {
            publish(syncing = false)
        }
    }

    /** "Back up my packages". Off keeps what is already saved. */
    fun setBackupEnabled(value: Boolean) {
        prefs.setBackupEnabled(value)
        if (value) {
            scope.launch { upload() }
        } else {
            backupFailure = null
            publish(syncing = _status.value.syncing)
        }
    }

    /**
     * Backs the packages up, and uploads a fresh snapshot while an assistant
     * is connected. Returns true when that snapshot was uploaded; the backup
     * has no part in the answer. Never throws (except for cancellation).
     */
    private suspend fun upload(withBackup: Boolean = true): Boolean {
        if (!store.isConfigured) return false
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val account = runCatching { store.currentAccount() }.getOrNull()
                setAccount(account)
                if (account == null) return@withLock false
                if (withBackup) backUp(account.uid)
                val key = uploadKey() ?: return@withLock false
                _status.update { it.copy(syncing = true) }
                var packageCount = -1
                var snapshotBytes = -1
                try {
                    val version = notifier.version.value
                    val now = System.currentTimeMillis()
                    val packages = repository.getPackagesForSnapshot(
                        receivedSince = now - PackageSnapshotBuilder.RECEIVED_KEEP_MS
                    )
                    val snapshot = PackageSnapshotBuilder.build(
                        packages = packages,
                        nowMs = now,
                        appVersion = BuildConfig.VERSION_NAME,
                        zone = ZoneId.systemDefault()
                    )
                    packageCount = (snapshot["packages"] as? List<*>)?.size ?: -1
                    snapshotBytes = PackageSnapshotBuilder.estimateSize(snapshot)
                    store.uploadSnapshot(account.uid, snapshot, key)
                    uploadedVersion = version
                    prefs.setLastSyncedAt(now)
                    uploadFailure = null
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "upload failed: ${e.javaClass.simpleName}")
                    uploadFailure = CloudSyncFailure.of(
                        CloudSyncFailure.STEP_UPLOAD,
                        e,
                        mapOf("Packages" to packageCount, "Snapshot size (bytes, estimated)" to snapshotBytes)
                    )
                    false
                } finally {
                    publish(syncing = false)
                }
            }
        }
    }

    /**
     * Google sign-in through Credential Manager. Needs an Activity context.
     * Turns the backup on and brings back what was saved before.
     */
    suspend fun signIn(activityContext: Context): Result<SignInResult> {
        if (!store.isConfigured) return Result.failure(IllegalStateException("Not available in this build"))
        return try {
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(GetSignInWithGoogleOption.Builder(store.webClientId).build())
                .build()
            val credential = CredentialManager.create(activityContext)
                .getCredential(activityContext, request)
                .credential
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                return Result.failure(IllegalStateException("Google did not return an account"))
            }
            val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
            val account = withContext(Dispatchers.IO) { store.signInWithGoogleIdToken(idToken) }
            setAccount(account)
            clearFailures()
            try {
                withContext(Dispatchers.IO) { mutex.withLock { reconcile(account.uid) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without knowing who the account is shared with, the screen
                // could claim "private" while an assistant still has access.
                Log.w(TAG, "reading sharing failed: ${e.javaClass.simpleName}")
                runCatching { store.signOut() }
                setAccount(null)
                return Result.failure(IllegalStateException("Couldn't read your cloud settings. Try again."))
            }
            prefs.setBackupEnabled(true)
            // Not a reason to refuse the sign-in: nothing is saved over the
            // backup before it was read, and every refresh tries again.
            val restored = try {
                withContext(Dispatchers.IO) { mutex.withLock { restoreBackup(account.uid) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "restoring failed: ${e.javaClass.simpleName}")
                null
            }
            // The first backup. And an assistant connected on another phone: this one uploads too.
            scope.launch { upload() }
            Result.success(SignInResult(restored = restored ?: 0, backupRead = restored != null))
        } catch (e: GetCredentialCancellationException) {
            Result.failure(CancellationException("Sign-in cancelled"))
        } catch (e: NoCredentialException) {
            Result.failure(IllegalStateException("No Google account found on this device"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "sign-in failed", e)
            Result.failure(e)
        }
    }

    suspend fun signOut(activityContext: Context) {
        runCatching { store.signOut() }
        setAccount(null)
        clearFailures()
        // Forget the chosen Google account too, so the next sign-in asks again.
        runCatching {
            CredentialManager.create(activityContext).clearCredentialState(ClearCredentialStateRequest())
        }
    }

    /**
     * Brings this phone in line with the cloud, which is what counts: the
     * account may have been connected, changed or disconnected on another
     * phone or before a reinstall. Also finishes work an earlier run left
     * behind (replaced keys, the old kind of assistant login).
     */
    private suspend fun reconcile(uid: String) {
        var sharing = store.readSharing(uid)
        var key = sharing.assistantKey
        val abilities = key?.let { store.readLinkAbilities(it) }
        if (key != null && abilities == null) {
            // The sharing document names a key whose link is gone.
            store.writeSharing(uid, null, sharing.retiredKeys)
            sharing = sharing.copy(assistantKey = null)
            key = null
        }
        if (key != prefs.assistantKey()) {
            prefs.setAssistantKey(key)
            if (key == null) forgetAssistant()
        }
        forgetLegacySwitchIfConnected()
        if (abilities != null) {
            val on = AssistantLinkFields.abilitiesOn(abilities)
            AssistantAbility.entries.forEach { prefs.setAllowed(it, it in on) }
            prefs.setAskBeforeAdding(abilities[AssistantLinkFields.ASK_BEFORE_ADDING] == true)
        }
        cleanUpLegacy(uid, sharing)
        if (sharing.retiredKeys.isNotEmpty()) {
            quietly("deleting replaced keys") { store.deleteRetired(uid, key, sharing.retiredKeys) }
        }
    }

    // The "Sync my packages" switch of earlier versions is only remembered
    // for someone who has no assistant (see CloudSyncPolicy.hasLeftoverData).
    private fun forgetLegacySwitchIfConnected() {
        if (CloudSyncPolicy.shouldForgetLegacySwitch(
                legacySyncEnabled = prefs.legacySyncEnabled.value,
                hasKey = prefs.assistantConnected.value
            )
        ) {
            prefs.clearLegacySyncEnabled()
        }
    }

    // Everything on the phone that belonged to a connected assistant.
    private suspend fun forgetAssistant() {
        prefs.clearAbilities()
        assistantCommands.onAssistantDisconnected()
    }

    /**
     * Assistants used to get an email-and-password login. That login can do
     * nothing any more; this removes what is left of it and sends the owner
     * to the setup step that creates a key instead.
     */
    private suspend fun cleanUpLegacy(uid: String, sharing: FirebaseCloudStore.Sharing) {
        if (!prefs.hasLegacyAssistant() && !sharing.hasLegacyLists) return
        if (sharing.assistantKey == null) announceMigration()
        var done = true
        prefs.legacyAssistantLogin()?.let { (email, password) ->
            done = quietly("deleting the old assistant login") { store.deleteLegacyAssistantUser(email, password) }
        }
        if (sharing.hasLegacyLists) {
            done = quietly("clearing the old sharing lists") {
                store.writeSharing(uid, sharing.assistantKey, sharing.retiredKeys)
            } && done
        }
        done = quietly("deleting the old requests") { store.deleteLegacyCommands(uid) } && done
        // Anything that failed is tried again on the next sync.
        if (done) prefs.clearLegacyAssistant()
    }

    private fun announceMigration() {
        if (prefs.migrationNotice.value) return
        prefs.setMigrationNotice(true)
        prefs.setSetupStep(AssistantSetupStep.PERMISSIONS.ordinal)
    }

    // Runs [block]; false when it failed. Logs the kind of failure only.
    private suspend fun quietly(what: String, block: suspend () -> Any?): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$what failed: ${e.javaClass.simpleName}")
        false
    }

    private fun linkAbilities(): Map<String, Boolean> =
        AssistantLinkFields.abilities(prefs.abilities(), prefs.askBeforeAdding.value)

    /**
     * Switches [ability] on or off. The switch on the phone and the cloud
     * must agree, so a change that could not be written to the cloud is
     * rolled back.
     */
    suspend fun setAbility(ability: AssistantAbility, value: Boolean): Result<Unit> {
        val previous = prefs.isAllowed(ability)
        if (previous == value) return Result.success(Unit)
        prefs.setAllowed(ability, value)
        return pushAbilities().onFailure { prefs.setAllowed(ability, previous) }
    }

    /** "Ask me before adding": the assistant reads it too, so it goes to the cloud as well. */
    suspend fun setAskBeforeAdding(value: Boolean): Result<Unit> {
        val previous = prefs.askBeforeAdding.value
        if (previous == value) return Result.success(Unit)
        prefs.setAskBeforeAdding(value)
        return pushAbilities().onFailure { prefs.setAskBeforeAdding(previous) }
    }

    /**
     * "Add and update packages": sets add, update and ask together and writes
     * them to the cloud in one go. Rolled back as a whole if that fails.
     * Packages that already wait for approval stay in the approval list.
     */
    suspend fun setPackageMode(mode: AssistantPackageMode): Result<Unit> {
        val target = mode.stored() ?: return Result.success(Unit)
        val before = AssistantPackageMode.Stored(
            prefs.isAllowed(AssistantAbility.ADD_PACKAGE),
            prefs.isAllowed(AssistantAbility.UPDATE_TRACKING),
            prefs.askBeforeAdding.value
        )
        if (before == target) return Result.success(Unit)
        storePackageMode(target)
        return pushAbilities().onFailure { storePackageMode(before) }
    }

    private fun storePackageMode(values: AssistantPackageMode.Stored) {
        prefs.setAllowed(AssistantAbility.ADD_PACKAGE, values.canAdd)
        prefs.setAllowed(AssistantAbility.UPDATE_TRACKING, values.canUpdate)
        prefs.setAskBeforeAdding(values.askBeforeAdding)
    }

    private suspend fun pushAbilities(): Result<Unit> = owned { _ ->
        // Before an assistant is connected there is nothing to write yet;
        // connecting writes the switches as they are then.
        prefs.assistantKey()?.let { store.setLinkAbilities(it, linkAbilities()) }
    }

    /**
     * Creates the assistant's key: a link document only that key opens,
     * holding the snapshot and what the assistant may do. From here on the
     * snapshot is uploaded at every refresh, until the assistant is
     * disconnected. Changes stay off until the owner turns them on. The key itself is never returned from
     * here; the screens ask for it when the owner taps "Copy key".
     */
    suspend fun connectAssistant(uploadAfter: Boolean = true): Result<Unit> = owned { uid ->
        mutex.withLock {
            reconcile(uid)
            if (prefs.assistantKey() == null) {
                val key = AssistantKey.generate()
                store.createLink(uid, key, linkAbilities(), retire = emptyList())
                prefs.setAssistantKey(key)
            }
            prefs.setMigrationNotice(false)
            forgetLegacySwitchIfConnected()
        }
        if (uploadAfter) scope.launch { upload() }
    }

    /**
     * Gives the assistant a new key. The old one opens nothing from the
     * moment this succeeds, and is then deleted with its requests. Requests
     * that were still waiting are handled first.
     */
    suspend fun replaceAssistantKey(): Result<Unit> = owned { uid ->
        mutex.withLock {
            val old = prefs.assistantKey() ?: throw IllegalStateException("No assistant is connected")
            quietly("handling requests before replacing the key") { assistantCommands.process(old) }
            val key = AssistantKey.generate()
            store.createLink(uid, key, linkAbilities(), retire = listOf(old))
            prefs.setAssistantKey(key)
            // If this fails the old link is already empty; the next sync deletes it.
            quietly("deleting the replaced key") { store.deleteRetired(uid, key, listOf(old)) }
        }
        scope.launch { upload() }
    }

    /**
     * The short text to paste to the assistant once, or null when none is
     * connected. Holds no secret. The full instructions are uploaded, now
     * once more: right after an app update they may not be there yet.
     */
    fun assistantPrompt(): String? {
        if (!mayCopy()) return null
        scope.launch { upload(withBackup = false) }
        return AssistantPromptBuilder.setupText(store.projectId)
    }

    /**
     * The key, for "Copy key" only. Never log it and never put it in an error
     * report. Null until the first upload was checked, like the prompt: an
     * assistant given them earlier would find nothing to read.
     */
    fun assistantKey(): String? = if (mayCopy()) prefs.assistantKey() else null

    private fun mayCopy(): Boolean =
        AssistantCopyPolicy.canCopy(prefs.assistantConnected.value, prefs.assistantVerified.value)

    /**
     * "Getting your packages ready": creates the link if there is none,
     * uploads the first summary and reads it back with the key alone. See
     * [AssistantFirstSync]. Safe to call again after a failure or when the
     * app was closed in between; it never makes a second link.
     */
    suspend fun prepareAssistant(): AssistantFirstSync.Outcome {
        if (!store.isConfigured) {
            return AssistantFirstSync.Outcome.Failed(
                AssistantFirstSync.Step.CREATE_LINK, timedOut = false, detail = "Not available in this build"
            )
        }
        return AssistantFirstSync(object : AssistantFirstSync.Ops {
            override suspend fun hasLink(): Boolean = prefs.assistantKey() != null
            override suspend fun createLink() = connectAssistant(uploadAfter = false).getOrThrow()
            override suspend fun uploadSummary() {
                if (!upload(withBackup = false)) throw IllegalStateException(uploadFailure?.summary ?: "The upload did not finish")
            }
            override suspend fun readBack(): AssistantReadBack {
                val key = prefs.assistantKey() ?: throw IllegalStateException("No assistant is connected")
                return linkReader.read(store.projectId, key)
            }
            override suspend fun markChecked() = prefs.setAssistantVerified(true)
        }).run()
    }

    /**
     * Disconnects the assistant: its key opens nothing from the moment this
     * succeeds, and the link and its requests are then deleted. The snapshot
     * is no longer uploaded; the backup goes on. The owner's own copy of the
     * snapshot stays in the cloud;
     * [deleteCloudData] removes that too.
     */
    suspend fun disconnectAssistant(): Result<Unit> = owned { uid ->
        mutex.withLock {
            val sharing = store.readSharing(uid)
            val keys = (listOfNotNull(prefs.assistantKey(), sharing.assistantKey) + sharing.retiredKeys).distinct()
            store.retireLinks(uid, keys)
            prefs.setAssistantKey(null)
            prefs.setSetupStep(CloudSyncPreferenceRepository.SETUP_NOT_RUNNING)
            forgetAssistant()
            clearFailures()
            quietly("deleting the disconnected key") { store.deleteRetired(uid, null, keys) }
        }
    }

    /**
     * Deletes everything this user uploaded (snapshot, backup, key, requests)
     * and what is left of an old assistant login, and switches the backup off,
     * or the next refresh would upload it all again. Call before signing out: only
     * the signed-in owner may delete.
     */
    suspend fun deleteCloudData(): Result<Unit> = owned { uid ->
        mutex.withLock {
            // First: if the deletion stops halfway, the next backup is written in full.
            prefs.forgetBackup()
            store.deleteAllData(uid)
            prefs.setBackupEnabled(false)
            prefs.legacyAssistantLogin()?.let { (email, password) ->
                quietly("deleting the old assistant login") { store.deleteLegacyAssistantUser(email, password) }
            }
            prefs.clearLegacyAssistant()
            prefs.setMigrationNotice(false)
            prefs.setAssistantKey(null)
            prefs.setSetupStep(CloudSyncPreferenceRepository.SETUP_NOT_RUNNING)
            forgetAssistant()
            prefs.clearLegacySyncEnabled()
            prefs.setLastSyncedAt(0L)
            clearFailures()
        }
    }

    // Runs [block] as the signed-in owner, off the main thread. Logs the
    // kind of failure only: a message could repeat a path that holds the key.
    private suspend fun owned(block: suspend (uid: String) -> Unit): Result<Unit> {
        if (!store.isConfigured) return Result.failure(IllegalStateException("Not available in this build"))
        return withContext(Dispatchers.IO) {
            try {
                val uid = store.currentAccount()?.uid
                    ?: return@withContext Result.failure(IllegalStateException("Sign in first"))
                block(uid)
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "assistant change failed: ${e.javaClass.simpleName}")
                Result.failure(e)
            }
        }
    }

    private companion object {
        const val TAG = "CloudSync"
        const val DEBOUNCE_MS = 5_000L
        // How long a refresh waits for a sync that is still running.
        const val LOCK_WAIT_MS = 3_000L
    }
}
