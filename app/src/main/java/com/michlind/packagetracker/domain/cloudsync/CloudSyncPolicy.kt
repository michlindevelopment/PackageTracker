package com.michlind.packagetracker.domain.cloudsync

/**
 * When Cloud sync uploads. There is no switch for it: a connected assistant
 * is what turns it on, and disconnecting turns it off.
 */
object CloudSyncPolicy {

    /**
     * Upload the summary of the packages? Only for a signed-in owner whose
     * assistant has a key. Signed in with no assistant uploads nothing.
     */
    fun shouldUpload(signedIn: Boolean, hasKey: Boolean): Boolean = signedIn && hasKey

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
