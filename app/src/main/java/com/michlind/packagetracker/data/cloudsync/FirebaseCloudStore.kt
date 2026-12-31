package com.michlind.packagetracker.data.cloudsync

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.WriteBatch
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.domain.cloudsync.AssistantKey
import com.michlind.packagetracker.domain.cloudsync.AssistantLinkFields
import com.michlind.packagetracker.domain.cloudsync.AssistantPromptBuilder
import com.michlind.packagetracker.domain.cloudsync.CloudCommand
import com.michlind.packagetracker.domain.cloudsync.withDeadline
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.tasks.await
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class CloudAccount(val uid: String, val email: String?)

/**
 * The only class that talks to Firebase. Layout and rules: docs/cloud-sync.md.
 *
 * The Firebase project comes from four BuildConfig values (firebase.properties
 * at build time) instead of google-services.json. When any is blank,
 * [isConfigured] is false and Firebase is never initialised. When they are
 * set, it is initialised on first use, not at app start.
 *
 * Documents are read and written as plain maps, never as classes, so the
 * release build's renaming cannot change a field name.
 */
@Singleton
class FirebaseCloudStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    val isConfigured: Boolean = listOf(
        BuildConfig.FIREBASE_PROJECT_ID,
        BuildConfig.FIREBASE_APPLICATION_ID,
        BuildConfig.FIREBASE_API_KEY,
        BuildConfig.FIREBASE_WEB_CLIENT_ID
    ).all { it.isNotBlank() }

    val webClientId: String get() = BuildConfig.FIREBASE_WEB_CLIENT_ID
    val projectId: String get() = BuildConfig.FIREBASE_PROJECT_ID

    private val app: FirebaseApp by lazy {
        check(isConfigured) { "Cloud sync is not configured in this build" }
        FirebaseApp.getApps(context).firstOrNull { it.name == APP_NAME }
            ?: FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setApplicationId(BuildConfig.FIREBASE_APPLICATION_ID)
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .build(),
                APP_NAME
            )
    }

    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance(app) }

    // A second, separate sign-in session, used only to delete the login an
    // assistant had before keys existed. Going through [auth] would sign the
    // owner out.
    private val legacyAuth: FirebaseAuth by lazy {
        check(isConfigured) { "Cloud sync is not configured in this build" }
        FirebaseAuth.getInstance(
            FirebaseApp.getApps(context).firstOrNull { it.name == ASSISTANT_APP_NAME }
                ?: FirebaseApp.initializeApp(context, app.options, ASSISTANT_APP_NAME)
        )
    }
    private val db: FirebaseFirestore by lazy { FirebaseFirestore.getInstance(app) }

    fun currentAccount(): CloudAccount? {
        if (!isConfigured) return null
        return auth.currentUser?.let { CloudAccount(it.uid, it.email) }
    }

    suspend fun signInWithGoogleIdToken(idToken: String): CloudAccount {
        val result = bounded {
            auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
        }
        val user = result.user ?: throw IOException("Sign-in returned no account")
        return CloudAccount(user.uid, user.email)
    }

    fun signOut() {
        if (isConfigured) auth.signOut()
    }

    /**
     * Uploads the snapshot: always to the owner's own document, and, while an
     * assistant is connected, into its link document too, there together with
     * the assistant's instructions of this app version. One batch, so the two
     * never disagree.
     */
    suspend fun uploadSnapshot(uid: String, snapshot: Map<String, Any>, assistantKey: String?) {
        val batch = db.batch()
        batch.set(snapshotDoc(uid), snapshot)
        if (assistantKey != null) {
            batch.update(
                linkDoc(assistantKey),
                AssistantLinkFields.SNAPSHOT,
                snapshot + AssistantPromptBuilder.uploadedInstructions(projectId)
            )
        }
        bounded { batch.commit().await() }
    }

    /** The backup of all packages (see PackageBackup), or null when there is none. */
    suspend fun readBackup(uid: String): ByteArray? {
        val doc = bounded { backupDoc(uid).get(Source.SERVER).await() }
        if (!doc.exists()) return null
        return (doc.get("data") as? Blob)?.toBytes() ?: throw IOException("The backup holds no data")
    }

    suspend fun writeBackup(uid: String, data: ByteArray, count: Int, appVersion: String) {
        bounded {
            backupDoc(uid).set(
                mapOf(
                    "data" to Blob.fromBytes(data),
                    "count" to count,
                    "app_version" to appVersion,
                    "saved_at" to FieldValue.serverTimestamp()
                )
            ).await()
        }
    }

    /**
     * What the owner's sharing document says: the assistant's key, keys that
     * were replaced and still have to be deleted, and whether it still holds
     * the lists of the old email-and-password assistants.
     */
    data class Sharing(val assistantKey: String?, val retiredKeys: List<String>, val hasLegacyLists: Boolean)

    suspend fun readSharing(uid: String): Sharing {
        val doc = bounded { sharingDoc(uid).get(Source.SERVER).await() }
        val data = doc.data.orEmpty()
        return Sharing(
            assistantKey = (data[FIELD_ASSISTANT_KEY] as? String)?.takeIf { AssistantKey.isValid(it) },
            retiredKeys = (data[FIELD_RETIRED_KEYS] as? List<*>).orEmpty()
                .filterIsInstance<String>().filter { AssistantKey.isValid(it) },
            hasLegacyLists = LEGACY_LISTS.any { (data[it] as? List<*>).orEmpty().isNotEmpty() }
        )
    }

    /** Rewrites the sharing document; this also drops the old assistants' lists. */
    suspend fun writeSharing(uid: String, assistantKey: String?, retiredKeys: List<String>) {
        bounded { sharingDoc(uid).set(sharingFields(assistantKey, retiredKeys)).await() }
    }

    /** What the assistant may do, as stored in its link document. Null when the link is gone. */
    suspend fun readLinkAbilities(key: String): Map<String, Any?>? {
        val doc = bounded { linkDoc(key).get(Source.SERVER).await() }
        if (!doc.exists()) return null
        @Suppress("UNCHECKED_CAST")
        return (doc.get(AssistantLinkFields.ABILITIES) as? Map<String, Any?>).orEmpty()
    }

    /**
     * Makes [newKey] the assistant's key, in one batch: creates its link
     * document, records it in the sharing document, and takes everything away
     * from the keys in [retire] (no snapshot, nothing allowed), so an old key
     * is useless from this moment. [retire] stays listed until [deleteRetired].
     */
    suspend fun createLink(uid: String, newKey: String, abilities: Map<String, Boolean>, retire: List<String>) {
        val retire = existing(retire)
        val batch = db.batch()
        batch.set(
            linkDoc(newKey),
            mapOf(
                AssistantLinkFields.OWNER to uid,
                AssistantLinkFields.ABILITIES to abilities,
                AssistantLinkFields.CREATED_AT to FieldValue.serverTimestamp()
            )
        )
        retire.forEach { empty(batch, it) }
        batch.set(sharingDoc(uid), sharingFields(newKey, retire))
        bounded { batch.commit().await() }
    }

    /** Takes everything away from [keys] and forgets the assistant's key, in one batch. */
    suspend fun retireLinks(uid: String, keys: List<String>) {
        val keys = existing(keys)
        val batch = db.batch()
        keys.forEach { empty(batch, it) }
        batch.set(sharingDoc(uid), sharingFields(null, keys))
        bounded { batch.commit().await() }
    }

    suspend fun setLinkAbilities(key: String, abilities: Map<String, Boolean>) {
        bounded { linkDoc(key).update(AssistantLinkFields.ABILITIES, abilities).await() }
    }

    /**
     * Deletes the link documents of [keys] with all their requests, then
     * drops them from the sharing document. Requests go first: only the
     * link's owner may delete them, and the link says who that is.
     */
    suspend fun deleteRetired(uid: String, assistantKey: String?, keys: List<String>) {
        if (keys.isEmpty()) return
        for (key in existing(keys)) {
            deleteAll(linkDoc(key).collection("commands"))
            bounded { linkDoc(key).delete().await() }
        }
        writeSharing(uid, assistantKey, emptyList())
    }

    /**
     * Requests waiting to be handled under [key]. Always asks the server: a
     * cached copy could show a request as pending that was already handled.
     */
    suspend fun pendingCommands(key: String, limit: Int): List<CloudCommand> {
        val result = bounded {
            linkDoc(key).collection("commands")
                .whereEqualTo("status", STATUS_PENDING)
                .limit(limit.toLong())
                .get(Source.SERVER)
                .await()
        }
        return result.documents.map { doc ->
            CloudCommand(
                id = doc.id,
                type = doc.get("type") as? String,
                packageId = doc.get("package_id") as? String,
                value = doc.get("value") as? String,
                createdAtMs = (doc.get("created_at") as? Timestamp)?.toDate()?.time ?: 0L,
                text = doc.data.orEmpty().mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap(),
                times = doc.data.orEmpty()
                    .mapNotNull { (key, value) -> (value as? Timestamp)?.let { key to it.toDate().time } }
                    .toMap(),
                numbers = doc.data.orEmpty()
                    .mapNotNull { (key, value) -> (value as? Number)?.let { key to it.toDouble() } }
                    .toMap()
            )
        }
    }

    /** Writes the outcome of a request; [timeField] gets the server's time. */
    suspend fun finishCommand(
        key: String,
        commandId: String,
        status: String,
        timeField: String,
        extra: Map<String, Any?> = emptyMap()
    ) {
        val fields = HashMap<String, Any?>(extra)
        fields["status"] = status
        fields[timeField] = FieldValue.serverTimestamp()
        bounded { linkDoc(key).collection("commands").document(commandId).update(fields).await() }
    }

    /** Tells a request what became of the picture it asked for. */
    suspend fun setCommandImageResult(key: String, commandId: String, result: String) {
        bounded {
            linkDoc(key).collection("commands").document(commandId).update("image_result", result).await()
        }
    }

    /**
     * Deletes the email-and-password login an assistant had before keys
     * existed. Only possible while signed in as it, hence the password.
     * Returns false when the sign-in is refused (the login is gone, the
     * password is not its password, or email sign-in was switched off for
     * the project), which means there is nothing left to try. A network
     * failure is thrown instead, so it can be tried again.
     */
    suspend fun deleteLegacyAssistantUser(email: String, password: String): Boolean {
        try {
            val result = try {
                bounded { legacyAuth.signInWithEmailAndPassword(email, password).await() }
            } catch (e: FirebaseAuthException) {
                return false
            }
            val user = result.user ?: return false
            bounded { user.delete().await() }
            return true
        } finally {
            legacyAuth.signOut()
        }
    }

    /** The requests of the old email-and-password assistants; nothing reads them any more. */
    suspend fun deleteLegacyCommands(uid: String) = deleteAll(userDoc(uid).collection("commands"))

    /**
     * Deletes everything this user uploaded. The keys go dead first, so
     * nobody else can read from that moment; then the requests, the links,
     * the snapshot, the backup and last the sharing document, which says what there is
     * to delete.
     */
    suspend fun deleteAllData(uid: String) {
        val sharing = readSharing(uid)
        val keys = (listOfNotNull(sharing.assistantKey) + sharing.retiredKeys).distinct()
        retireLinks(uid, keys)
        deleteRetired(uid, null, keys)
        bounded { snapshotDoc(uid).delete().await() }
        bounded { backupDoc(uid).delete().await() }
        deleteLegacyCommands(uid)
        bounded { sharingDoc(uid).delete().await() }
    }

    // Only links that are still there: changing one that is gone would fail the whole batch.
    private suspend fun existing(keys: List<String>): List<String> =
        keys.distinct().filter { key -> bounded { linkDoc(key).get(Source.SERVER).await() }.exists() }

    // A link that opens nothing: no snapshot and nothing allowed.
    private fun empty(batch: WriteBatch, key: String) {
        batch.update(
            linkDoc(key),
            mapOf(
                AssistantLinkFields.ABILITIES to AssistantLinkFields.abilities(emptySet(), askBeforeAdding = false),
                AssistantLinkFields.SNAPSHOT to FieldValue.delete()
            )
        )
    }

    private fun sharingFields(assistantKey: String?, retiredKeys: List<String>): Map<String, Any> = buildMap {
        if (assistantKey != null) put(FIELD_ASSISTANT_KEY, assistantKey)
        if (retiredKeys.isNotEmpty()) put(FIELD_RETIRED_KEYS, retiredKeys)
    }

    private suspend fun deleteAll(collection: CollectionReference) {
        while (true) {
            val page = bounded { collection.limit(DELETE_BATCH).get(Source.SERVER).await() }
            if (page.isEmpty) break
            val batch = db.batch()
            page.documents.forEach { batch.delete(it.reference) }
            bounded { batch.commit().await() }
        }
    }

    private fun userDoc(uid: String): DocumentReference = db.collection("users").document(uid)

    private fun sharingDoc(uid: String): DocumentReference = userDoc(uid).collection("access").document("sharing")

    private fun linkDoc(key: String): DocumentReference = db.collection("assistant_links").document(key)

    private fun snapshotDoc(uid: String): DocumentReference =
        userDoc(uid).collection("snapshot").document("current")

    // Next to the snapshot, so the same owner-only rule covers it.
    private fun backupDoc(uid: String): DocumentReference =
        userDoc(uid).collection("snapshot").document("backup")

    /**
     * Firestore tasks wait for the server and never fail just because the
     * phone is offline, so every call gets a deadline. A write that runs out
     * of time stays queued in Firestore's local cache and is sent later.
     */
    private suspend fun <T> bounded(block: suspend () -> T): T = withDeadline(TIMEOUT_MS, block)

    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_AWAITING_APPROVAL = "awaiting_approval"
        const val STATUS_APPLIED = "applied"
        const val STATUS_REJECTED = "rejected"
        const val STATUS_UNDONE = "undone"

        private const val FIELD_ASSISTANT_KEY = "assistant_key"
        private const val FIELD_RETIRED_KEYS = "retired_keys"
        // What the sharing document held for the old email-and-password assistants.
        private val LEGACY_LISTS = listOf("readers", "writers", "can_add_package", "can_update_tracking")

        private const val APP_NAME = "cloudsync"
        private const val ASSISTANT_APP_NAME = "cloudsync-assistant"
        private const val DELETE_BATCH = 200L
        private const val TIMEOUT_MS = 30_000L
    }
}
