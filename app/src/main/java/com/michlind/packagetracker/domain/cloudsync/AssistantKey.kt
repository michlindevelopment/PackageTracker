package com.michlind.packagetracker.domain.cloudsync

import java.security.SecureRandom
import java.util.Base64

/**
 * The one secret an assistant gets: a random key that is the id of the
 * owner's link document in the cloud. Whoever knows it can read that one
 * document and leave requests under it; nobody can list or guess keys.
 * Pure Kotlin.
 */
object AssistantKey {

    const val LENGTH = 43
    private const val BYTES = 32

    /** What the security rules accept as a key. */
    val FORMAT = Regex("^[A-Za-z0-9_-]{43}$")

    private val secureRandom = SecureRandom()

    fun isValid(key: String?): Boolean = key != null && FORMAT.matches(key) && !isReserved(key)

    // The database keeps ids of the form __x__ for itself.
    private fun isReserved(key: String): Boolean = key.startsWith("__")

    /**
     * 256 random bits as 43 URL-safe characters. [fill] supplies the bytes
     * (the system's secure random by default; tests pass their own).
     */
    fun generate(fill: (ByteArray) -> Unit = secureRandom::nextBytes): String {
        while (true) {
            val bytes = ByteArray(BYTES).also(fill)
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            if (isValid(key)) return key
        }
    }

    private val IN_PATH = Regex("assistant_links/[A-Za-z0-9_-]{20,}")

    /**
     * [text] with any key taken out. A key shows up in the path of its link
     * document, which the database repeats in its error messages.
     */
    fun scrub(text: String): String = text.replace(IN_PATH, "assistant_links/<key>")

    /** For a screen: the first and last characters only, never the whole key. */
    fun masked(key: String): String =
        if (key.length < 12) "••••" else key.take(4) + "…" + key.takeLast(4)
}

/** The names of the link document's fields that say what the assistant may do. */
object AssistantLinkFields {
    const val OWNER = "owner"
    const val ABILITIES = "abilities"
    const val CREATED_AT = "created_at"
    const val SNAPSHOT = "snapshot"

    const val CAN_SET_LOCAL_TRACKING = "can_set_local_tracking"
    const val CAN_ADD_PACKAGE = "can_add_package"
    const val CAN_UPDATE_TRACKING = "can_update_tracking"
    const val ASK_BEFORE_ADDING = "ask_before_adding"

    /** The abilities map exactly as it is stored: always all four, each true or false. */
    fun abilities(on: Set<AssistantAbility>, askBeforeAdding: Boolean): Map<String, Boolean> = mapOf(
        CAN_SET_LOCAL_TRACKING to (AssistantAbility.SET_LOCAL_TRACKING in on),
        CAN_ADD_PACKAGE to (AssistantAbility.ADD_PACKAGE in on),
        CAN_UPDATE_TRACKING to (AssistantAbility.UPDATE_TRACKING in on),
        ASK_BEFORE_ADDING to askBeforeAdding
    )

    /** The abilities that are on in a stored map; anything but `true` is off. */
    fun abilitiesOn(stored: Map<String, Any?>?): Set<AssistantAbility> =
        AssistantAbility.entries.filter { stored?.get(it.linkField) == true }.toSet()
}
