package com.michlind.packagetracker.data.cloudsync

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.michlind.packagetracker.data.db.AssistantActivityEntity
import com.michlind.packagetracker.data.db.AssistantDao
import com.michlind.packagetracker.data.db.AssistantSourceKeyEntity
import com.michlind.packagetracker.data.preferences.CloudSyncPreferenceRepository
import com.michlind.packagetracker.domain.cloudsync.AddPackageRequest
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantCommandValidator
import com.michlind.packagetracker.domain.cloudsync.AssistantContext
import com.michlind.packagetracker.domain.cloudsync.AssistantDecision
import com.michlind.packagetracker.data.cloudsync.photo.AssistantPhotoFetcher
import com.michlind.packagetracker.data.cloudsync.photo.PhotoFetch
import com.michlind.packagetracker.domain.cloudsync.AssistantPackages
import com.michlind.packagetracker.domain.cloudsync.AssistantPhotos
import com.michlind.packagetracker.domain.cloudsync.AssistantPrice
import com.michlind.packagetracker.domain.cloudsync.AssistantRateLimit
import com.michlind.packagetracker.domain.cloudsync.AssistantTakeover
import com.michlind.packagetracker.domain.cloudsync.AssistantText
import com.michlind.packagetracker.domain.cloudsync.CloudCommand
import com.michlind.packagetracker.domain.cloudsync.CloudCommandDecision
import com.michlind.packagetracker.domain.cloudsync.CloudCommandValidator
import com.michlind.packagetracker.domain.cloudsync.UpdateTrackingRequest
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.util.Money
import com.michlind.packagetracker.util.NotificationUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/** One line of the activity list on the Personal Assistant page. */
data class AssistantActivity(
    val id: Long,
    val type: String,
    val state: String,
    val reason: String?,
    val packageId: Long?,
    val packageName: String,
    val summary: String,
    val createdAt: Long,
    /** Why the picture the request asked for was not added, if it was not. */
    val photoNote: String? = null
) {
    val isAwaitingApproval: Boolean get() = state == FirebaseCloudStore.STATUS_AWAITING_APPROVAL
    /** The package it added is an AliExpress order by now (the import took it over). */
    val isTakenOver: Boolean
        get() = state == FirebaseCloudStore.STATUS_APPLIED && reason == AssistantTakeover.REASON_TAKEN_OVER
    val canUndo: Boolean get() = state == FirebaseCloudStore.STATUS_APPLIED && !isTakenOver
}

/**
 * Carries out what the user's assistant asked for through the cloud: setting
 * a local courier number, adding a package, updating a package's tracking.
 *
 * Every request is checked by the pure validators first, leaves one line in
 * the activity log, and is reported back to the cloud. The log is also what
 * Undo and the approval list work from.
 */
@Singleton
class AssistantCommandProcessor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: FirebaseCloudStore,
    private val prefs: CloudSyncPreferenceRepository,
    private val repository: PackageRepository,
    private val dao: AssistantDao,
    private val photos: AssistantPhotoFetcher,
    private val gson: Gson
) {
    /** The newest [ACTIVITY_SHOWN] entries, newest first. */
    val activity: Flow<List<AssistantActivity>> =
        dao.observeActivity(ACTIVITY_SHOWN).map { rows -> rows.map { it.toActivity() } }

    // What one handled request means for the notification at the end.
    private data class Outcome(
        val activityId: Long,
        val packageId: Long?,
        val kind: Kind,
        val title: String,
        val text: String
    )

    private enum class Kind { ADDED, UPDATED, AWAITING }

    // The packages and used source keys while a batch is handled, kept up to
    // date in memory instead of re-reading the whole table per request.
    private class Batch(val packages: MutableList<TrackedPackage>, val seenKeys: MutableMap<String, Long>)

    /**
     * Handles the pending requests left under [key], oldest first, up to the daily
     * allowance. The rest stays pending in the cloud for a later sync.
     */
    suspend fun process(key: String) {
        runCatching { backfillReportedStatuses() }
        val now = System.currentTimeMillis()
        val remaining = AssistantRateLimit.remaining(
            nowMs = now,
            addEnabledAtMs = prefs.addEnabledAt(),
            handledInWindow = dao.countActivitySince(now - AssistantRateLimit.WINDOW_MS)
        )
        if (remaining <= 0) return
        val commands = store.pendingCommands(key, limit = remaining).sortedBy { it.createdAtMs }
        if (commands.isEmpty()) return

        val batch = newBatch()
        val outcomes = mutableListOf<Outcome>()
        try {
            for (command in commands) {
                handle(key, command, batch)?.let(outcomes::add)
            }
        } finally {
            // Tell the user about what was done even if a later step failed:
            // a change made from outside must never be silent.
            notifyUser(outcomes)
            runCatching { dao.trimActivity(ACTIVITY_KEPT, now - AssistantRateLimit.WINDOW_MS) }
        }
    }

    /**
     * Downloads the pictures that applied requests asked for and have not
     * been tried yet. Each is tried once. Slow, so it runs after the upload.
     */
    suspend fun fetchPendingPhotos(key: String) = withContext(Dispatchers.IO) {
        for (row in dao.getPendingPhotos(PHOTOS_PER_RUN)) {
            val url = row.imageUrl ?: continue
            val packageId = row.packageId ?: continue
            // Written before the attempt: a picture is tried once, also when
            // the app is stopped in the middle of it.
            dao.setPhotoResult(row.id, AssistantPhotos.notAdded(AssistantPhotos.REASON_INTERRUPTED), null, null)
            val before = repository.getPackageById(packageId)
            var file: String? = null
            val failure: String? = when {
                before == null -> AssistantPhotos.REASON_PACKAGE_GONE
                !AssistantPhotos.mayReplace(before) -> AssistantPhotos.REASON_HAS_PHOTO
                else -> when (val fetched = photos.fetch(url)) {
                    is PhotoFetch.Failed -> fetched.reason
                    is PhotoFetch.Saved -> {
                        // The download took a while: look again before using it.
                        val stillApplied = dao.getActivity(row.id)?.state == FirebaseCloudStore.STATUS_APPLIED
                        if (stillApplied && repository.setAssistantPhoto(packageId, fetched.uri)) {
                            file = fetched.uri
                            null
                        } else {
                            photos.delete(fetched.uri)
                            if (stillApplied) AssistantPhotos.REASON_HAS_PHOTO else AssistantPhotos.REASON_UNDONE
                        }
                    }
                }
            }
            val result = failure?.let(AssistantPhotos::notAdded) ?: AssistantPhotos.RESULT_ADDED
            dao.setPhotoResult(row.id, result, file, before?.photoUri?.takeIf { file != null && it.isNotBlank() })
            // The package matters, the note on the request does not.
            try {
                store.setCommandImageResult(key, row.commandId, result)
            } catch (e: Exception) {
                Log.w(TAG, "Could not report a picture result: ${e.javaClass.simpleName}")
            }
        }
        runCatching {
            val inUse = repository.getAllPackages().flatMap { it.allPhotoUris } + dao.getPhotoFilesInUse()
            photos.deleteUnused(inUse.toSet(), System.currentTimeMillis() - UNUSED_PHOTO_AGE_MS)
        }
        Unit
    }

    /**
     * Once after an update of the app: lines the assistant reported earlier
     * were stored without the status they came with. It is put back from the
     * activity log, so that an earlier report can count like a new one.
     */
    private suspend fun backfillReportedStatuses() {
        val local = context.getSharedPreferences(LOCAL_PREFS, Context.MODE_PRIVATE)
        if (local.getBoolean(KEY_STATUS_BACKFILLED, false)) return
        for (row in dao.getActivityByState(FirebaseCloudStore.STATUS_APPLIED)) {
            val pkg = row.packageId?.let { repository.getPackageById(it) } ?: continue
            val marked = when (row.type) {
                AssistantCommandValidator.TYPE_UPDATE_TRACKING -> {
                    // The summary starts with the status when one was given.
                    val first = row.summary.substringBefore(" · ")
                    val status = PackageStatus.entries.firstOrNull { it.displayName == first } ?: continue
                    val undo = row.undoJson?.let(::readFields).orEmpty()
                    fun ids(prefix: String) = undo[prefix + AssistantPackages.KEY_EVENTS].orEmpty()
                        .split(AssistantPackages.EVENT_SEPARATOR).filter { it.isNotEmpty() }.toSet()
                    val added = ids(AFTER) - ids(BEFORE)
                    AssistantPackages.withReportedStatus(pkg, status, row.createdAt) {
                        AssistantPackages.eventId(it) in added
                    }
                }
                AssistantCommandValidator.TYPE_ADD_PACKAGE -> {
                    val request = row.payloadJson?.let(::readFields)?.let(AddPackageRequest::fromFields) ?: continue
                    val status = request.status ?: continue
                    AssistantPackages.withReportedStatus(pkg, status, row.createdAt) { event ->
                        if (request.eventAtMs != null) event.time == request.eventAtMs
                        else kotlin.math.abs(event.time - row.createdAt) < ADD_LINE_SLACK_MS
                    }
                }
                else -> continue
            }
            if (marked != pkg) repository.updatePackage(marked)
        }
        local.edit().putBoolean(KEY_STATUS_BACKFILLED, true).apply()
    }

    private suspend fun newBatch() = Batch(
        packages = repository.getAllPackages().toMutableList(),
        seenKeys = dao.getSourceKeys().associate { it.sourceKey to it.packageId }.toMutableMap()
    )

    private fun contextOf(batch: Batch) = AssistantContext(
        connected = prefs.assistantConnected.value,
        abilities = prefs.abilities(),
        nowMs = System.currentTimeMillis(),
        packages = batch.packages,
        seenSourceKeys = batch.seenKeys
    )

    private suspend fun handle(key: String, command: CloudCommand, batch: Batch): Outcome? {
        // Handled before, but the report did not reach the cloud: report
        // again instead of doing it twice.
        dao.getActivityByCommand(command.id)?.let { earlier ->
            report(key, earlier)
            return null
        }
        return when (command.type) {
            CloudCommandValidator.TYPE_SET_LOCAL_TRACKING -> handleSetLocalTracking(key, command, batch)
            AssistantCommandValidator.TYPE_ADD_PACKAGE,
            AssistantCommandValidator.TYPE_UPDATE_TRACKING ->
                when (val decision = AssistantCommandValidator.validate(command, contextOf(batch))) {
                    is AssistantDecision.Reject -> {
                        reject(key, command, decision.reason, decision.existingPackageId, describe(command))
                        null
                    }
                    is AssistantDecision.Add -> handleAdd(key, command, decision.request, batch)
                    is AssistantDecision.Update -> handleUpdate(key, command, decision.request, decision.pkg, batch)
                }
            else -> {
                reject(key, command, CloudCommandValidator.REASON_UNKNOWN_TYPE, null, command.type.orEmpty().take(40))
                null
            }
        }
    }

    // --- set_local_tracking --------------------------------------------------

    private suspend fun handleSetLocalTracking(key: String, command: CloudCommand, batch: Batch): Outcome? {
        val allowed = prefs.assistantConnected.value && prefs.isAllowed(AssistantAbility.SET_LOCAL_TRACKING)
        val decision = CloudCommandValidator.validate(command, allowed) { id ->
            batch.packages.firstOrNull { it.id == id }
        }
        return when (decision) {
            is CloudCommandDecision.Reject -> {
                reject(key, command, decision.reason, null, "Local tracking number")
                null
            }
            is CloudCommandDecision.Apply -> {
                repository.setLocalTrackingNumber(decision.packageId, decision.value)
                replaceInBatch(batch, decision.packageId)
                val row = record(
                    command = command,
                    state = FirebaseCloudStore.STATUS_APPLIED,
                    packageId = decision.packageId,
                    packageName = decision.packageName,
                    summary = "Local tracking number: ${decision.value}",
                    undo = mapOf(
                        BEFORE + AssistantPackages.KEY_LOCAL_TRACKING to decision.previousValue.orEmpty(),
                        AFTER + AssistantPackages.KEY_LOCAL_TRACKING to decision.value
                    )
                )
                report(key, row, extra = mapOf("previous_value" to decision.previousValue))
                if (decision.isNoOp) null
                else Outcome(
                    activityId = row.id,
                    packageId = decision.packageId,
                    kind = Kind.UPDATED,
                    title = "Local tracking number changed",
                    text = "Your assistant set the local tracking number of ${decision.packageName} to ${decision.value}"
                )
            }
        }
    }

    // --- add_package ---------------------------------------------------------

    private suspend fun handleAdd(key: String, command: CloudCommand, request: AddPackageRequest, batch: Batch): Outcome {
        if (prefs.askBeforeAdding.value) {
            val row = record(
                command = command,
                state = FirebaseCloudStore.STATUS_AWAITING_APPROVAL,
                packageId = null,
                packageName = request.name,
                summary = describe(request),
                payload = request.toFields(),
                imageUrl = request.imageUrl
            )
            // Reserve the key so the same parcel cannot queue up twice.
            dao.insertSourceKey(AssistantSourceKeyEntity(request.sourceKey, NO_PACKAGE, System.currentTimeMillis()))
            batch.seenKeys[request.sourceKey] = NO_PACKAGE
            report(key, row)
            return Outcome(row.id, null, Kind.AWAITING, "", "")
        }
        val row = record(
            command = command,
            state = FirebaseCloudStore.STATUS_APPLIED,
            packageId = null,
            packageName = request.name,
            summary = describe(request),
            payload = request.toFields(),
            imageUrl = request.imageUrl
        )
        val applied = applyAdd(row, request, batch)
        report(key, applied)
        return Outcome(
            activityId = applied.id,
            packageId = applied.packageId,
            kind = Kind.ADDED,
            title = "Package added by your assistant",
            text = "${request.name} was added. Tap Undo to remove it."
        )
    }

    /** Creates the package and marks [row] applied. */
    private suspend fun applyAdd(row: AssistantActivityEntity, request: AddPackageRequest, batch: Batch?): AssistantActivityEntity {
        val now = System.currentTimeMillis()
        val pkg = AssistantPackages.newPackage(request, now)
        val id = repository.addPackage(pkg)
        dao.insertSourceKey(AssistantSourceKeyEntity(request.sourceKey, id, now))
        batch?.packages?.add(pkg.copy(id = id))
        batch?.seenKeys?.put(request.sourceKey, id)
        dao.finishActivity(row.id, FirebaseCloudStore.STATUS_APPLIED, null, id, request.name, null)
        return row.copy(state = FirebaseCloudStore.STATUS_APPLIED, packageId = id, packageName = request.name)
    }

    // --- update_tracking -----------------------------------------------------

    private suspend fun handleUpdate(
        key: String,
        command: CloudCommand,
        request: UpdateTrackingRequest,
        pkg: TrackedPackage,
        batch: Batch
    ): Outcome {
        val now = System.currentTimeMillis()
        val updated = AssistantPackages.applyUpdate(pkg, request, now)
        repository.updatePackage(updated)
        // Packages combined into one parcel share the local courier number.
        request.localTracking?.let { repository.setLocalTrackingNumber(pkg.id, it) }
        replaceInBatch(batch, pkg.id)
        val name = pkg.name.ifBlank { pkg.trackingNumber }.ifBlank { "Package ${pkg.id}" }
        val undo = AssistantPackages.undoState(pkg).mapKeys { BEFORE + it.key } +
            AssistantPackages.undoState(updated).mapKeys { AFTER + it.key }
        val row = record(
            command = command,
            state = FirebaseCloudStore.STATUS_APPLIED,
            packageId = pkg.id,
            packageName = name,
            summary = describe(request),
            undo = undo,
            imageUrl = request.imageUrl
        )
        report(key, row)
        return Outcome(
            activityId = row.id,
            packageId = pkg.id,
            kind = Kind.UPDATED,
            title = "Package updated by your assistant",
            text = "$name: ${describe(request)}"
        )
    }

    private suspend fun replaceInBatch(batch: Batch, packageId: Long) {
        val fresh = repository.getPackageById(packageId) ?: return
        val index = batch.packages.indexOfFirst { it.id == packageId }
        if (index >= 0) batch.packages[index] = fresh
    }

    // --- Undo, approve, decline (from the page or the notification) -----------

    /** Puts things back the way they were before the request [activityId]. */
    suspend fun undo(activityId: Long): Boolean = withContext(Dispatchers.IO) {
        val row = dao.getActivity(activityId) ?: return@withContext false
        if (row.state != FirebaseCloudStore.STATUS_APPLIED) return@withContext false
        val undo = row.undoJson?.let(::readFields).orEmpty()
        val before = undo.filterKeys { it.startsWith(BEFORE) }.mapKeys { it.key.removePrefix(BEFORE) }
        val after = undo.filterKeys { it.startsWith(AFTER) }.mapKeys { it.key.removePrefix(AFTER) }
        val packageId = row.packageId
        when (row.type) {
            AssistantCommandValidator.TYPE_ADD_PACKAGE -> {
                val current = packageId?.let { repository.getPackageById(it) }
                // The AliExpress import has since made this package one of
                // its orders. Undo would delete an imported order, so it
                // does nothing: the package is the user's to delete.
                if (row.reason == AssistantTakeover.REASON_TAKEN_OVER ||
                    (current != null && !current.isFromAssistant)
                ) {
                    dao.markAddsTakenOver(row.packageId ?: NO_PACKAGE, AssistantTakeover.REASON_TAKEN_OVER)
                    NotificationUtils.cancelAssistantChangeNotification(context, row.id)
                    return@withContext false
                }
                // The source key stays known, so it is not added again.
                if (current != null) repository.deletePackage(current.id)
                photos.delete(row.imageFile)
            }
            AssistantCommandValidator.TYPE_UPDATE_TRACKING -> {
                val current = packageId?.let { repository.getPackageById(it) }
                if (current != null) {
                    val restored = AssistantPackages.undoUpdate(current, before, after)
                    repository.updatePackage(restored)
                    if (restored.localTrackingNumber != current.localTrackingNumber) {
                        repository.setLocalTrackingNumber(current.id, restored.localTrackingNumber)
                    }
                    // The picture goes back too, while it is still the one this request put there.
                    row.imageFile?.let { file ->
                        if (repository.restoreAssistantPhoto(current.id, file, row.imagePrev)) photos.delete(file)
                    }
                }
            }
            CloudCommandValidator.TYPE_SET_LOCAL_TRACKING -> {
                val current = packageId?.let { repository.getPackageById(it) }
                // Only while it is still the value the assistant set.
                if (current != null &&
                    current.localTrackingNumber.orEmpty() == after[AssistantPackages.KEY_LOCAL_TRACKING].orEmpty()
                ) {
                    repository.setLocalTrackingNumber(
                        current.id,
                        before[AssistantPackages.KEY_LOCAL_TRACKING]?.ifEmpty { null }
                    )
                }
            }
        }
        dao.setActivityState(row.id, FirebaseCloudStore.STATUS_UNDONE)
        NotificationUtils.cancelAssistantChangeNotification(context, row.id)
        reportLater(row.copy(state = FirebaseCloudStore.STATUS_UNDONE))
        true
    }

    /** Adds the package of a request that waited for approval. */
    suspend fun approve(activityId: Long): Boolean = withContext(Dispatchers.IO) {
        approve(activityId, newBatch())
    }

    /** Approves everything that waits; returns how many packages were added. */
    suspend fun approveAll(): Int = withContext(Dispatchers.IO) {
        val batch = newBatch()
        dao.getActivityByState(FirebaseCloudStore.STATUS_AWAITING_APPROVAL).count { approve(it.id, batch) }
    }

    private suspend fun approve(activityId: Long, batch: Batch): Boolean {
        val row = dao.getActivity(activityId) ?: return false
        if (row.state != FirebaseCloudStore.STATUS_AWAITING_APPROVAL) return false
        val request = row.payloadJson?.let(::readFields)?.let(AddPackageRequest::fromFields)
        if (request == null) {
            finishRejected(row, CloudCommandValidator.REASON_INVALID_VALUE, null)
            return false
        }
        // Things may have changed while it waited (the user added it by hand).
        // Its own reservation of the key does not count against it.
        val context = contextOf(batch).let { it.copy(seenSourceKeys = it.seenSourceKeys - request.sourceKey) }
        return when (val decision = AssistantCommandValidator.checkAdd(request, context)) {
            is AssistantDecision.Add -> {
                reportLater(applyAdd(row, request, batch))
                true
            }
            is AssistantDecision.Reject -> {
                finishRejected(row, decision.reason, decision.existingPackageId)
                false
            }
            is AssistantDecision.Update -> false
        }
    }

    /** The owner does not want the package of a waiting request. */
    suspend fun decline(activityId: Long) = withContext(Dispatchers.IO) {
        val row = dao.getActivity(activityId) ?: return@withContext
        if (row.state != FirebaseCloudStore.STATUS_AWAITING_APPROVAL) return@withContext
        // Remember the key: a declined parcel should not be offered again.
        row.payloadJson?.let(::readFields)?.get("source_key")?.let { key ->
            dao.insertSourceKey(AssistantSourceKeyEntity(key, NO_PACKAGE, System.currentTimeMillis()))
        }
        finishRejected(row, AssistantCommandValidator.REASON_DECLINED, null)
    }

    /** The assistant was disconnected: nothing of it should wait for approval any more. */
    suspend fun onAssistantDisconnected() = withContext(Dispatchers.IO) {
        dao.getActivityByState(FirebaseCloudStore.STATUS_AWAITING_APPROVAL).forEach { row ->
            dao.finishActivity(
                row.id, FirebaseCloudStore.STATUS_REJECTED, AssistantCommandValidator.REASON_DECLINED,
                row.packageId, row.packageName, row.undoJson
            )
        }
    }

    private suspend fun finishRejected(row: AssistantActivityEntity, reason: String, existingPackageId: Long?) {
        dao.finishActivity(
            row.id, FirebaseCloudStore.STATUS_REJECTED, reason,
            existingPackageId ?: row.packageId, row.packageName, row.undoJson
        )
        reportLater(row.copy(state = FirebaseCloudStore.STATUS_REJECTED, reason = reason, packageId = existingPackageId))
    }

    // --- The activity log and the report to the cloud --------------------------

    private suspend fun reject(key: String, command: CloudCommand, reason: String, existingPackageId: Long?, summary: String) {
        val row = record(
            command = command,
            state = FirebaseCloudStore.STATUS_REJECTED,
            reason = reason,
            packageId = existingPackageId,
            packageName = command.text["name"]?.let(AssistantText::clean)?.take(AssistantCommandValidator.MAX_NAME).orEmpty(),
            summary = summary
        )
        report(key, row)
    }

    private suspend fun record(
        command: CloudCommand,
        state: String,
        packageId: Long?,
        packageName: String,
        summary: String,
        reason: String? = null,
        payload: Map<String, String>? = null,
        undo: Map<String, String>? = null,
        imageUrl: String? = null
    ): AssistantActivityEntity {
        val row = AssistantActivityEntity(
            commandId = command.id,
            type = command.type.orEmpty().take(40),
            state = state,
            reason = reason,
            packageId = packageId,
            packageName = packageName,
            summary = summary.take(MAX_SUMMARY),
            payloadJson = payload?.let(gson::toJson),
            undoJson = undo?.let(gson::toJson),
            createdAt = System.currentTimeMillis(),
            imageUrl = imageUrl
        )
        val id = dao.insertActivity(row)
        return if (id > 0) row.copy(id = id) else dao.getActivityByCommand(command.id) ?: row
    }

    /** Writes the outcome of [row] to its request document in the cloud. */
    private suspend fun report(key: String, row: AssistantActivityEntity, extra: Map<String, Any?> = emptyMap()) {
        val fields = HashMap<String, Any?>(extra)
        val timeField = when (row.state) {
            FirebaseCloudStore.STATUS_APPLIED -> {
                fields["package_name"] = row.packageName
                if (row.type == AssistantCommandValidator.TYPE_ADD_PACKAGE) {
                    fields["package_id"] = row.packageId?.toString()
                }
                "applied_at"
            }
            FirebaseCloudStore.STATUS_REJECTED -> {
                fields["reason"] = row.reason
                // For a duplicate: the package that is already there.
                if (row.reason == AssistantCommandValidator.REASON_DUPLICATE && row.packageId != null &&
                    row.packageId != NO_PACKAGE
                ) {
                    fields["existing_package_id"] = row.packageId.toString()
                }
                "rejected_at"
            }
            FirebaseCloudStore.STATUS_AWAITING_APPROVAL -> "awaiting_since"
            else -> "undone_at"
        }
        store.finishCommand(key, row.commandId, row.state, timeField, fields)
    }

    // From the page or a notification: the local change is done and stands
    // whether or not the cloud can be told right now.
    private suspend fun reportLater(row: AssistantActivityEntity) {
        try {
            val key = prefs.assistantKey() ?: return
            report(key, row)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "reporting ${row.state} failed: ${e.javaClass.simpleName}")
        }
    }

    // One notification per change is fine for one change. A batch (the first
    // scan of a mailbox) gets a single summary instead.
    private fun notifyUser(outcomes: List<Outcome>) {
        val changes = outcomes.filter { it.kind != Kind.AWAITING }
        val awaiting = outcomes.count { it.kind == Kind.AWAITING }
        if (changes.size == 1 && awaiting == 0) {
            val one = changes.single()
            NotificationUtils.sendAssistantChangeNotification(context, one.activityId, one.packageId, one.title, one.text)
            return
        }
        if (changes.isEmpty() && awaiting == 0) return
        val added = changes.count { it.kind == Kind.ADDED }
        val updated = changes.count { it.kind == Kind.UPDATED }
        val parts = listOfNotNull(
            added.takeIf { it > 0 }?.let { "added ${plural(it, "package")}" },
            updated.takeIf { it > 0 }?.let { "updated ${plural(it, "package")}" }
        )
        val lines = listOfNotNull(
            parts.takeIf { it.isNotEmpty() }?.let { "Your assistant ${it.joinToString(" and ")}." },
            awaiting.takeIf { it > 0 }?.let { "${plural(it, "package")} from your assistant wait for your approval." }
        )
        NotificationUtils.sendAssistantSummaryNotification(
            context,
            title = if (changes.isEmpty()) "Approve packages from your assistant" else "Your assistant made changes",
            text = lines.joinToString(" ") + " Open Personal Assistant to review or undo."
        )
    }

    private fun plural(count: Int, noun: String) = if (count == 1) "1 $noun" else "$count ${noun}s"

    // --- Display text ----------------------------------------------------------

    private fun describe(request: AddPackageRequest): String = listOfNotNull(
        request.store,
        request.status?.displayName,
        request.tracking?.let { "Tracking $it" },
        request.eventText,
        request.price?.let(::describe)
    ).joinToString(" · ").ifBlank { "New package" }

    private fun describe(request: UpdateTrackingRequest): String = listOfNotNull(
        request.status?.displayName,
        request.eventText,
        request.tracking?.let { "Tracking $it" },
        request.localTracking?.let { "Local tracking $it" },
        request.courier?.let { "Courier $it" },
        request.etaMs?.let { "Expected ${DATE.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))}" },
        request.price?.let(::describe),
        request.imageUrl?.let { "Photo" }
    ).joinToString(" · ")

    private fun describe(price: AssistantPrice): String = "Price ${Money.format(price.amount, price.currency)}"

    // A refused request is described from what it claimed, cleaned and short.
    private fun describe(command: CloudCommand): String =
        listOfNotNull(command.text["package_status"], command.text["event_text"], command.text["tracking"])
            .joinToString(" · ") { AssistantText.clean(it).take(60) }
            .ifBlank { if (command.type == AssistantCommandValidator.TYPE_ADD_PACKAGE) "New package" else "Update" }

    private fun readFields(json: String): Map<String, String> = try {
        gson.fromJson<Map<String, String>>(json, object : TypeToken<Map<String, String>>() {}.type) ?: emptyMap()
    } catch (_: Exception) {
        emptyMap()
    }

    private fun AssistantActivityEntity.toActivity() = AssistantActivity(
        id = id,
        type = type,
        state = state,
        reason = reason,
        packageId = packageId?.takeIf { it != NO_PACKAGE },
        packageName = packageName,
        summary = summary,
        createdAt = createdAt,
        photoNote = AssistantPhotos.note(imageResult)
    )

    companion object {
        private const val TAG = "AssistantCommands"

        /** Entries shown on the page. */
        const val ACTIVITY_SHOWN = 50
        /** Entries kept; everything from the last day is kept as well, for the daily limit. */
        private const val ACTIVITY_KEPT = 50
        private const val MAX_SUMMARY = 300

        private const val BEFORE = "before."
        private const val AFTER = "after."

        /** A source key that is known but has no package (waiting, or declined). */
        private const val NO_PACKAGE = 0L

        private const val PHOTOS_PER_RUN = 10
        private const val UNUSED_PHOTO_AGE_MS = 60L * 60 * 1000
        private const val LOCAL_PREFS = "assistant_commands"
        private const val KEY_STATUS_BACKFILLED = "reported_status_backfilled"
        private const val ADD_LINE_SLACK_MS = 5_000L

        private val DATE = DateTimeFormatter.ISO_LOCAL_DATE
    }
}
