package com.michlind.packagetracker.domain.cloudsync

/**
 * The screens of "Connect your assistant", in order. Four of them are pages
 * the user reads; [PREPARING] is the short wait between the second and the
 * third, while the first upload is made and checked.
 */
enum class AssistantSetupStep {
    /** What this is, and the Google sign-in. */
    WELCOME,
    /** What the assistant may do; "Create key" is pressed here. */
    PERMISSIONS,
    /** Creating the link, uploading the first summary and reading it back. */
    PREPARING,
    /** Hand the prompt and the key to the assistant. */
    CONNECT,
    /** Done. */
    DONE;

    /** The page dot this step lights, 0 to [pageCount] - 1. The wait belongs to the second page. */
    val page: Int
        get() = when (this) {
            WELCOME -> 0
            PERMISSIONS, PREPARING -> 1
            CONNECT -> 2
            DONE -> 3
        }

    /**
     * Where Back leads. The wait is never a place to go back to, and neither
     * is the sign-in page when it was skipped ([signInSkipped]).
     */
    fun previous(signInSkipped: Boolean = false): AssistantSetupStep? = when (this) {
        WELCOME -> null
        PERMISSIONS -> WELCOME.takeUnless { signInSkipped }
        PREPARING, CONNECT -> PERMISSIONS
        DONE -> CONNECT
    }

    fun next(): AssistantSetupStep? = entries.getOrNull(ordinal + 1)

    companion object {
        const val pageCount: Int = 4

        /** [saved] is the stored ordinal; anything unknown starts from the top. */
        fun fromSaved(saved: Int): AssistantSetupStep = entries.getOrNull(saved) ?: WELCOME

        /**
         * The six-screen setup of earlier versions stored its own ordinals
         * (intro, account, key, permissions, details, done). Returns the
         * ordinal to store now; a setup that is not running stays that way.
         */
        fun fromLegacyOrdinal(saved: Int): Int = when (saved) {
            0, 1 -> WELCOME.ordinal
            2, 3 -> PERMISSIONS.ordinal
            4 -> CONNECT.ordinal
            5 -> DONE.ordinal
            else -> saved
        }
    }
}

/** What has really been done so far, whatever screen was last open. */
data class AssistantSetupProgress(
    val signedIn: Boolean,
    val assistantConnected: Boolean,
    /** The first summary was uploaded and read back with the key. */
    val verified: Boolean
) {
    /** Where to open the setup: as [resumeAt], and someone who is signed in is not shown the sign-in page. */
    fun openAt(saved: AssistantSetupStep): AssistantSetupStep =
        resumeAt(saved).let { if (it == AssistantSetupStep.WELCOME && signedIn) AssistantSetupStep.PERMISSIONS else it }

    /** May the user move on from [step]? */
    fun canLeave(step: AssistantSetupStep): Boolean = when (step) {
        AssistantSetupStep.WELCOME -> signedIn
        AssistantSetupStep.PERMISSIONS -> signedIn
        AssistantSetupStep.PREPARING,
        AssistantSetupStep.CONNECT,
        AssistantSetupStep.DONE -> assistantConnected && verified
    }

    /**
     * Where to reopen a setup that was left at [saved]. Never further than
     * what has actually been done: someone who signed out or disconnected in
     * the meantime goes back to the step that needs redoing, and nobody
     * reaches the prompt and the key before the first upload was checked.
     */
    fun resumeAt(saved: AssistantSetupStep): AssistantSetupStep = when {
        !signedIn -> AssistantSetupStep.WELCOME
        // No link yet: one is only ever created by pressing "Create key".
        !assistantConnected -> minOf(saved, AssistantSetupStep.PERMISSIONS)
        !verified -> minOf(saved, AssistantSetupStep.PREPARING)
        saved == AssistantSetupStep.PREPARING -> AssistantSetupStep.CONNECT
        else -> saved
    }
}

/** The prompt and the key can be copied only once an assistant reading with them would get data. */
object AssistantCopyPolicy {
    fun canCopy(assistantConnected: Boolean, verified: Boolean): Boolean = assistantConnected && verified
}
