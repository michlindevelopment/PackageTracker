package com.michlind.packagetracker.data.db

/** A constant so a unit test can run exactly what the DAO runs. */
object RefreshSql {
    /**
     * Packages worth asking the carrier about. Leaves out everything in
     * Received (the user has it, nothing more to learn), NOT_YET_SENT (no real
     * tracking number to query) and DELIVERED (terminal). A package that only
     * shows DELIVERED because the user's assistant said so, while the carrier
     * itself is not there yet, is still asked about.
     */
    const val ELIGIBLE =
        "SELECT * FROM packages WHERE isReceived = 0 AND trackingNumber != '' AND status != 'NOT_YET_SENT' " +
            "AND (status != 'DELIVERED' OR (carrierStatus IS NOT NULL AND carrierStatus != 'DELIVERED'))"
}
