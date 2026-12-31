package com.michlind.packagetracker.data.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.michlind.packagetracker.domain.cloudsync.AssistantAbility
import com.michlind.packagetracker.domain.cloudsync.AssistantSetupStep
import com.michlind.packagetracker.domain.cloudsync.AssistantDefaults
import com.michlind.packagetracker.util.KeystoreCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Settings of the optional Cloud sync feature. Nothing leaves the phone until
 * the user signs in with Google. From then on the packages are backed up,
 * and an assistant can be connected.
 */
@Singleton
class CloudSyncPreferenceRepository @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _legacySyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_LEGACY_ENABLED, false))
    /**
     * The "Sync my packages" switch of earlier versions was left on. It no
     * longer switches anything: uploading now follows the connected
     * assistant. Only read to tell someone without an assistant that what
     * they uploaded back then is still in the cloud.
     */
    val legacySyncEnabled: StateFlow<Boolean> = _legacySyncEnabled.asStateFlow()

    private val _lastSyncedAt = MutableStateFlow(prefs.getLong(KEY_LAST_SYNCED_AT, 0L))
    /** Epoch ms of the last successful upload, 0 = never. */
    val lastSyncedAt: StateFlow<Long> = _lastSyncedAt.asStateFlow()

    private val _assistantConnected = MutableStateFlow(prefs.contains(KEY_ASSISTANT_KEY))
    /** An assistant's key exists. That is what turns uploading on; there is no other switch. */
    val assistantConnected: StateFlow<Boolean> = _assistantConnected.asStateFlow()

    private val _allowWrites = MutableStateFlow(prefs.getBoolean(KEY_ALLOW_WRITES, false))
    /** Whether that assistant may also set local tracking numbers. */
    val allowWrites: StateFlow<Boolean> = _allowWrites.asStateFlow()

    /** Forgets the old switch: the data was deleted, or an assistant is connected. */
    fun clearLegacySyncEnabled() {
        if (!_legacySyncEnabled.value) return
        prefs.edit { remove(KEY_LEGACY_ENABLED) }
        _legacySyncEnabled.value = false
    }

    fun setLastSyncedAt(value: Long) {
        prefs.edit { putLong(KEY_LAST_SYNCED_AT, value) }
        _lastSyncedAt.value = value
    }

    private val _backupEnabled = MutableStateFlow(prefs.getBoolean(KEY_BACKUP_ENABLED, true))
    /** Back up the packages while signed in. Signing in turns it on; deleting the uploaded data turns it off. */
    val backupEnabled: StateFlow<Boolean> = _backupEnabled.asStateFlow()

    fun setBackupEnabled(value: Boolean) {
        prefs.edit { putBoolean(KEY_BACKUP_ENABLED, value) }
        _backupEnabled.value = value
    }

    private val _lastBackupAt = MutableStateFlow(prefs.getLong(KEY_LAST_BACKUP_AT, 0L))
    /** Epoch ms when the backup was last known to hold everything on this phone, 0 = never. */
    val lastBackupAt: StateFlow<Long> = _lastBackupAt.asStateFlow()

    /** What the last backup held (PackageBackup.fingerprint), so an unchanged list is not saved again. */
    fun backupFingerprint(): String? = prefs.getString(KEY_BACKUP_FINGERPRINT, null)

    fun setBackedUp(fingerprint: String, at: Long) {
        prefs.edit {
            putString(KEY_BACKUP_FINGERPRINT, fingerprint)
            putLong(KEY_LAST_BACKUP_AT, at)
        }
        _lastBackupAt.value = at
    }

    /** The next backup is written whatever it holds. */
    fun forgetBackup() {
        prefs.edit {
            remove(KEY_BACKUP_FINGERPRINT)
            remove(KEY_LAST_BACKUP_AT)
        }
        _lastBackupAt.value = 0L
    }

    // A file that Android's own backup leaves out. If it came back with an
    // older copy of the app's data, that older list would replace the backup.
    private val restoredMarker = File(context.noBackupFilesDir, "cloud_backup_restored_for")

    /**
     * The backup of account [uid] was already put on this phone. Until then
     * nothing may be saved over it: after a reinstall the list here is empty.
     */
    fun isBackupRestored(uid: String): Boolean =
        runCatching { restoredMarker.readText() }.getOrNull() == uid

    fun setBackupRestored(uid: String) = restoredMarker.writeText(uid)

    /**
     * The assistant's key, or null when none is connected. It is a secret:
     * stored encrypted with a Keystore key, never logged, and never part of
     * an error report.
     */
    fun assistantKey(): String? =
        prefs.getString(KEY_ASSISTANT_KEY, null)?.let { KeystoreCipher.decrypt(KEY_ALIAS, it) }

    /** Records the connected assistant's key. Pass null to forget it. */
    fun setAssistantKey(key: String?) {
        val stored = key?.let { KeystoreCipher.encrypt(KEY_ALIAS, it) }
        prefs.edit {
            if (stored != null) putString(KEY_ASSISTANT_KEY, stored) else remove(KEY_ASSISTANT_KEY)
        }
        if (stored == null) KeystoreCipher.deleteKey(KEY_ALIAS)
        _assistantConnected.value = stored != null
        // A new key opens a new link: its first upload has not been checked yet.
        setAssistantVerified(false)
    }

    // A connection made before this check existed counts as checked: it has been in use.
    private val _assistantVerified =
        MutableStateFlow(prefs.getBoolean(KEY_ASSISTANT_VERIFIED, prefs.contains(KEY_ASSISTANT_KEY)))
    /**
     * The first summary was uploaded and read back with the key alone. Until
     * then the prompt and the key cannot be copied anywhere.
     */
    val assistantVerified: StateFlow<Boolean> = _assistantVerified.asStateFlow()

    fun setAssistantVerified(value: Boolean) {
        prefs.edit { putBoolean(KEY_ASSISTANT_VERIFIED, value) }
        _assistantVerified.value = value
    }

    /**
     * The email-and-password login an assistant had before keys existed, as
     * (email, password), when this phone created one and it has not been
     * removed yet. Only read to delete that login.
     */
    fun legacyAssistantLogin(): Pair<String, String>? {
        val email = prefs.getString(KEY_LEGACY_EMAIL, "").orEmpty()
        val password = prefs.getString(KEY_LEGACY_SECRET, null)?.let { KeystoreCipher.decrypt(LEGACY_ALIAS, it) }
        return if (email.isNotBlank() && !password.isNullOrBlank()) email to password else null
    }

    /** An assistant was connected the old way and has not been moved to a key yet. */
    fun hasLegacyAssistant(): Boolean = prefs.getString(KEY_LEGACY_UID, "").orEmpty().isNotBlank()

    /** Forgets the old login for good. */
    fun clearLegacyAssistant() {
        prefs.edit {
            remove(KEY_LEGACY_UID)
            remove(KEY_LEGACY_EMAIL)
            remove(KEY_LEGACY_SECRET)
        }
        KeystoreCipher.deleteKey(LEGACY_ALIAS)
    }

    private val _migrationNotice = MutableStateFlow(prefs.getBoolean(KEY_MIGRATION_NOTICE, false))
    /** The setup has to explain that the old login was replaced by a key. */
    val migrationNotice: StateFlow<Boolean> = _migrationNotice.asStateFlow()

    fun setMigrationNotice(value: Boolean) {
        prefs.edit { putBoolean(KEY_MIGRATION_NOTICE, value) }
        _migrationNotice.value = value
    }

    private val _setupStep = MutableStateFlow(readSetupStep())

    // The six-screen setup of earlier versions stored its own numbering under another name.
    private fun readSetupStep(): Int {
        if (prefs.contains(KEY_SETUP_STEP)) return prefs.getInt(KEY_SETUP_STEP, SETUP_NOT_RUNNING)
        if (!prefs.contains(KEY_LEGACY_SETUP_STEP)) return SETUP_NOT_RUNNING
        val carried = AssistantSetupStep.fromLegacyOrdinal(prefs.getInt(KEY_LEGACY_SETUP_STEP, SETUP_NOT_RUNNING))
        prefs.edit { putInt(KEY_SETUP_STEP, carried).remove(KEY_LEGACY_SETUP_STEP) }
        return carried
    }
    /**
     * Where "Connect your assistant" was left (a step's ordinal), or
     * [SETUP_NOT_RUNNING] when it was never started or has been finished.
     */
    val setupStep: StateFlow<Int> = _setupStep.asStateFlow()

    fun setSetupStep(value: Int) {
        prefs.edit { putInt(KEY_SETUP_STEP, value) }
        _setupStep.value = value
    }

    private val _allowAddPackages = MutableStateFlow(prefs.getBoolean(KEY_ALLOW_ADD, false))
    /** Whether the assistant may add packages it found. */
    val allowAddPackages: StateFlow<Boolean> = _allowAddPackages.asStateFlow()

    private val _allowUpdateTracking = MutableStateFlow(prefs.getBoolean(KEY_ALLOW_UPDATE, false))
    /** Whether the assistant may update the tracking of existing packages. */
    val allowUpdateTracking: StateFlow<Boolean> = _allowUpdateTracking.asStateFlow()

    private val _askBeforeAdding =
        MutableStateFlow(prefs.getBoolean(KEY_ASK_BEFORE_ADDING, AssistantDefaults.ASK_BEFORE_ADDING))
    /** Added packages wait for the owner's approval instead of appearing at once. */
    val askBeforeAdding: StateFlow<Boolean> = _askBeforeAdding.asStateFlow()

    /** When "add packages" was last switched on (epoch ms), 0 = never. Starts the first-batch allowance. */
    fun addEnabledAt(): Long = prefs.getLong(KEY_ADD_ENABLED_AT, 0L)

    fun setAllowAddPackages(value: Boolean) {
        val turnedOn = value && !_allowAddPackages.value
        prefs.edit {
            putBoolean(KEY_ALLOW_ADD, value)
            if (turnedOn) putLong(KEY_ADD_ENABLED_AT, System.currentTimeMillis())
        }
        _allowAddPackages.value = value
    }

    fun setAllowUpdateTracking(value: Boolean) {
        prefs.edit { putBoolean(KEY_ALLOW_UPDATE, value) }
        _allowUpdateTracking.value = value
    }

    fun setAskBeforeAdding(value: Boolean) {
        prefs.edit { putBoolean(KEY_ASK_BEFORE_ADDING, value) }
        _askBeforeAdding.value = value
    }

    /** The abilities that are switched on. */
    fun abilities(): Set<AssistantAbility> = buildSet {
        if (_allowWrites.value) add(AssistantAbility.SET_LOCAL_TRACKING)
        if (_allowAddPackages.value) add(AssistantAbility.ADD_PACKAGE)
        if (_allowUpdateTracking.value) add(AssistantAbility.UPDATE_TRACKING)
    }

    fun isAllowed(ability: AssistantAbility): Boolean = ability in abilities()

    fun setAllowed(ability: AssistantAbility, value: Boolean) = when (ability) {
        AssistantAbility.SET_LOCAL_TRACKING -> setAllowWrites(value)
        AssistantAbility.ADD_PACKAGE -> setAllowAddPackages(value)
        AssistantAbility.UPDATE_TRACKING -> setAllowUpdateTracking(value)
    }

    /** Every ability off: no assistant, or a new one that has been given nothing yet. */
    fun clearAbilities() = AssistantAbility.entries.forEach { setAllowed(it, false) }

    fun setAllowWrites(value: Boolean) {
        prefs.edit { putBoolean(KEY_ALLOW_WRITES, value) }
        _allowWrites.value = value
    }

    companion object {
        const val SETUP_NOT_RUNNING = -1

        private const val KEY_BACKUP_ENABLED = "cloud_backup_enabled"
        private const val KEY_LAST_BACKUP_AT = "cloud_backup_last_at"
        private const val KEY_BACKUP_FINGERPRINT = "cloud_backup_fingerprint"
        private const val KEY_SETUP_STEP = "cloud_sync_setup_step_v2"
        private const val KEY_LEGACY_SETUP_STEP = "cloud_sync_setup_step"
        private const val KEY_ASSISTANT_VERIFIED = "cloud_sync_assistant_verified"
        private const val KEY_MIGRATION_NOTICE = "cloud_sync_migration_notice"
        private const val KEY_ALLOW_ADD = "cloud_sync_allow_add_packages"
        private const val KEY_ALLOW_UPDATE = "cloud_sync_allow_update_tracking"
        private const val KEY_ASK_BEFORE_ADDING = "cloud_sync_ask_before_adding"
        private const val KEY_ADD_ENABLED_AT = "cloud_sync_add_enabled_at"
        private const val PREFS_NAME = "ptracker_settings"
        // Written by versions that had a "Sync my packages" switch.
        private const val KEY_LEGACY_ENABLED = "cloud_sync_enabled"
        private const val KEY_LAST_SYNCED_AT = "cloud_sync_last_synced_at"
        private const val KEY_ASSISTANT_KEY = "cloud_sync_assistant_key"
        private const val KEY_ALIAS = "cloud_sync_assistant_key"
        // Written by versions that gave the assistant an email-and-password login.
        private const val KEY_LEGACY_UID = "cloud_sync_assistant_uid"
        private const val KEY_ALLOW_WRITES = "cloud_sync_allow_writes"
        private const val KEY_LEGACY_EMAIL = "cloud_sync_assistant_email"
        private const val KEY_LEGACY_SECRET = "cloud_sync_assistant_secret"
        private const val LEGACY_ALIAS = "cloud_sync_assistant"
    }
}
