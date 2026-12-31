package com.michlind.packagetracker.domain.cloudsync

/**
 * When Cloud sync uploads. The summary for an assistant has no switch: a
 * connected assistant turns it on, and disconnecting turns it off. The backup
 * of the packages needs only the sign-in.
 */
object CloudSyncPolicy {

    /**
     * Upload the summary of the packages? Only for a signed-in owner whose
     * assistant has a key.
     */
    fun shouldUpload(signedIn: Boolean, hasKey: Boolean): Boolean = signedIn && hasKey

    /**
     * Back up the packages? Needs no assistant. [restored] is whether this
     * account's backup was already put on this phone: after a reinstall the
     * list here is empty and must not replace it. [packageCount] 0 never
     * replaces a backup either.
     */
    fun shouldBackUp(signedIn: Boolean, enabled: Boolean, restored: Boolean, packageCount: Int): Boolean =
        signedIn && enabled && restored && packageCount > 0

    /**
     * Read what the cloud says about the connection, and the assistant's
     * requests? Needs the owner only: a key made on another phone is found
     * this way.
     */
    fun shouldReadCloud(signedIn: Boolean): Boolean = signedIn

    /**
     * Earlier versions had a "Sync my packages" switch that uploaded with no
     * assistant connected. Someone who left it on and has no assistant now
     * uploads nothing any more, but what was uploaded then is still in the
     * cloud: the Personal Assistant page says so and offers to delete it.
     *
     * [legacySyncEnabled] is that old switch as it was last stored.
     */
    fun hasLeftoverData(legacySyncEnabled: Boolean, signedIn: Boolean, hasKey: Boolean): Boolean =
        legacySyncEnabled && signedIn && !hasKey

    /**
     * The old switch has nothing left to say once an assistant is connected
     * (the data is in use again); deleting the data forgets it as well.
     */
    fun shouldForgetLegacySwitch(legacySyncEnabled: Boolean, hasKey: Boolean): Boolean =
        legacySyncEnabled && hasKey
}
